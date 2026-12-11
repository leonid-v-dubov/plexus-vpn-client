package ing.plexus.vpn.vkturnharvest.internal

import ing.plexus.vpn.vkturnharvest.HarvestHttpTransport
import ing.plexus.vpn.vkturnharvest.HarvestOutcome
import ing.plexus.vpn.vkturnharvest.VkTurnCredential
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal class HttpHarvestChain(
    private val transport: HarvestHttpTransport,
    private val uuid: () -> String = { UUID.randomUUID().toString() },
    private val nowEpochSec: () -> Long = { System.currentTimeMillis() / 1000L },
    private val nanoTime: () -> Long = System::nanoTime,
) {
    @Volatile
    var currentStage: String = "chain-bootstrap"
        private set

    fun harvest(deadlineNanos: Long, startedNanos: Long): HarvestOutcome {
        return try {
            val credential = runChain(deadlineNanos)
            HarvestOutcome.Success(
                credential = credential,
                elapsedMs = ((nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L),
            )
        } catch (termination: TerminatingFailure) {
            termination.outcome
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            HarvestOutcome.Failure.ChainBroken("harvester-runtime", "unexpected-exception")
        }
    }

    private fun runChain(deadlineNanos: Long): VkTurnCredential {
        val guestScope = "calls/" + hex32().take(12)
        val guestText = api(
            stage = STAGE_AUTH_GUEST,
            url = "https://u.myteam.vmailru.net/api/v150/rapi/auth/guest?application_key=workspace&format=json",
            contentType = CONTENT_TYPE_JSON,
            body = buildJsonObject {
                put("reqId", uuid())
                putJsonObject("params") {
                    put("name", "Guest")
                    putJsonArray("scopes") { add(guestScope) }
                }
            }.toString().toByteArray(Charsets.UTF_8),
            deadlineNanos = deadlineNanos,
        )
        val guest = parseJson(STAGE_AUTH_GUEST, guestText)
        if (guest.statusCode() != 20_000) {
            throw apiError(STAGE_AUTH_GUEST, guestText)
        }
        val guestResults = guest["results"] as? JsonObject
        val guestToken = guestResults.stringValue("token")
        val guestTs = guestResults?.get("ts")?.jsonPrimitive?.contentOrNull
        if (guestToken == null || guestToken.isBlank() || guestTs == null) {
            throw chainFailure(STAGE_AUTH_GUEST, "missing-guest-token")
        }

        val startSessionText = api(
            stage = STAGE_WIM_START_SESSION,
            url = "https://u.myteam.vmailru.net/wim/aim/startSession",
            contentType = CONTENT_TYPE_FORM,
            body = formBody(
                linkedMapOf(
                    "k" to "ic1zmlWFTdkiTnkL",
                    "view" to "online",
                    "clientName" to "webVKTeams",
                    "language" to "en-US",
                    "sessionTimeout" to "2592000",
                    "assertCaps" to CAPS,
                    "events" to "myInfo,presence,buddylist,typing,hist,webrtcMsg",
                    "a" to guestToken,
                    "ts" to guestTs,
                ),
            ),
            deadlineNanos = deadlineNanos,
        )
        val startSession = parseJson(STAGE_WIM_START_SESSION, startSessionText)
        val wimResponse = startSession["response"] as? JsonObject
        if (wimResponse?.get("statusCode")?.jsonPrimitive?.intOrNull != 200) {
            throw chainFailure(STAGE_WIM_START_SESSION, "wim-status-not-200")
        }
        val aimsid = (wimResponse["data"] as? JsonObject).stringValue("aimsid")
        if (aimsid.isNullOrBlank()) {
            throw chainFailure(STAGE_WIM_START_SESSION, "missing-aimsid")
        }

        val callTokenText = api(
            stage = STAGE_OKCALLS_AUTH_TOKEN,
            url = "https://u.myteam.vmailru.net/api/v150/rapi/okcalls/getAuthToken?application_key=workspace&format=json",
            contentType = CONTENT_TYPE_JSON,
            body = buildJsonObject {
                put("reqId", uuid())
                put("aimsid", aimsid)
            }.toString().toByteArray(Charsets.UTF_8),
            deadlineNanos = deadlineNanos,
        )
        val callTokenAnswer = parseJson(STAGE_OKCALLS_AUTH_TOKEN, callTokenText)
        if (callTokenAnswer.statusCode() != 20_000) {
            throw apiError(STAGE_OKCALLS_AUTH_TOKEN, callTokenText)
        }
        val callResults = callTokenAnswer["results"] as? JsonObject
        val callToken = callResults.stringValue("token")
        val apiServer = callResults.stringValue("apiServer")
        if (callToken == null || callToken.isBlank() || apiServer == null || apiServer.isBlank()) {
            throw chainFailure(STAGE_OKCALLS_AUTH_TOKEN, "missing-call-token")
        }
        if (!allowedApiServer(apiServer)) {
            throw chainFailure(STAGE_OKCALLS_AUTH_TOKEN, "unexpected-api-server")
        }

        var endpointBase: String = apiServer
        while (endpointBase.endsWith('/')) {
            endpointBase = endpointBase.dropLast(1)
        }
        val endpoint = "$endpointBase/fb.do"
        val sessionData = buildJsonObject {
            put("auth_token", callToken)
            put("device_id", hex32())
            put("version", 3)
            put("client_version", JsonPrimitive(1.1))
            put("client_type", "SDK_JS")
        }.toString()
        val anonymLoginText = api(
            stage = STAGE_ANONYM_LOGIN,
            url = endpoint,
            contentType = CONTENT_TYPE_FORM,
            body = formBody(
                linkedMapOf(
                    "method" to "auth.anonymLogin",
                    "format" to "JSON",
                    "application_key" to OK_APP_KEY,
                    "session_data" to sessionData,
                ),
            ),
            deadlineNanos = deadlineNanos,
        )
        val anonymLogin = parseJson(STAGE_ANONYM_LOGIN, anonymLoginText)
        val sessionKey = anonymLogin.stringValue("session_key")
        if (sessionKey.isNullOrBlank()) {
            throw chainFailure(STAGE_ANONYM_LOGIN, "missing-session-key")
        }

        val conversationId = "wv-" + hex32().take(16)
        val startConversationText = api(
            stage = STAGE_START_CONVERSATION,
            url = endpoint,
            contentType = CONTENT_TYPE_FORM,
            body = formBody(
                linkedMapOf(
                    "method" to "vchat.startConversation",
                    "format" to "JSON",
                    "application_key" to OK_APP_KEY,
                    "session_key" to sessionKey,
                    "anonymToken" to callToken,
                    "conversationId" to conversationId,
                    "isVideo" to "false",
                    "protocolVersion" to "6",
                    "createJoinLink" to "true",
                ),
            ),
            deadlineNanos = deadlineNanos,
        )
        return when (
            val parsed = CredentialParser.parseStartConversation(
                body = startConversationText,
                harvestedAtEpochSec = nowEpochSec(),
            )
        ) {
            is CredentialParser.Result.Parsed -> parsed.credential
            is CredentialParser.Result.ApiError -> if ("challenge" in parsed.classification) {
                throw TerminatingFailure(
                    HarvestOutcome.Failure.AntiBot(STAGE_START_CONVERSATION + ": " + parsed.classification),
                )
            } else {
                throw chainFailure(STAGE_START_CONVERSATION, parsed.classification)
            }
            is CredentialParser.Result.Malformed -> throw chainFailure(STAGE_START_CONVERSATION, parsed.reason)
        }
    }

    private fun api(
        stage: String,
        url: String,
        contentType: String,
        body: ByteArray,
        deadlineNanos: Long,
    ): String {
        currentStage = stage
        val remainingMs = ((deadlineNanos - nanoTime()) / 1_000_000L).coerceAtLeast(1L)
        val requestTimeoutMs = minOf(STAGE_TIMEOUT_MS, remainingMs).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val reply = try {
            transport.post(url, contentType, body, requestTimeoutMs)
        } catch (io: IOException) {
            throw TerminatingFailure(
                HarvestOutcome.Failure.Network(stage + ": " + io.javaClass.simpleName),
            )
        }
        if (reply.status !in 200..299) {
            throw TerminatingFailure(HarvestOutcome.Failure.Network(stage + ": http-" + reply.status))
        }
        if (looksAntiBot(reply.body)) {
            throw TerminatingFailure(HarvestOutcome.Failure.AntiBot(stage + ": challenge-response"))
        }
        return reply.body
    }

    private fun parseJson(stage: String, text: String): JsonObject {
        val element = try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            throw chainFailure(stage, "malformed-json length=${text.length}")
        }
        return element as? JsonObject
            ?: throw chainFailure(stage, "malformed-json length=${text.length}")
    }

    private fun apiError(stage: String, text: String): TerminatingFailure {
        if (looksAntiBot(text)) {
            return TerminatingFailure(HarvestOutcome.Failure.AntiBot(stage + ": challenge-response"))
        }
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val code = parsed?.let { root ->
            (root["status"] as? JsonObject)?.get("code")?.jsonPrimitive?.contentOrNull
                ?: root["error_code"]?.jsonPrimitive?.contentOrNull
        } ?: "unknown"
        return chainFailure(stage, "api-error-$code")
    }

    private fun chainFailure(stage: String, detail: String): TerminatingFailure =
        TerminatingFailure(HarvestOutcome.Failure.ChainBroken(stage, detail))

    private fun formBody(fields: LinkedHashMap<String, String>): ByteArray =
        fields.entries.joinToString("&") { (key, value) ->
            urlEncode(key) + "=" + urlEncode(value)
        }.toByteArray(Charsets.UTF_8)

    private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun allowedApiServer(apiServer: String): Boolean {
        val uri = try {
            URI(apiServer)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme == "https" && (host == "calls.okcdn.ru" || host.endsWith(".okcdn.ru"))
    }

    private fun looksAntiBot(text: String): Boolean {
        val normalized = text.lowercase()
        return "captcha" in normalized ||
            "smartcaptcha" in normalized ||
            "challenge-platform" in normalized ||
            "perimeterx" in normalized ||
            "areyouahuman" in normalized
    }

    private fun JsonObject?.stringValue(key: String): String? =
        this?.get(key)?.jsonPrimitive?.contentOrNull

    private fun JsonObject.statusCode(): Int? =
        (this["status"] as? JsonObject)?.get("code")?.jsonPrimitive?.intOrNull

    private fun hex32(): String = uuid().replace("-", "")

    private class TerminatingFailure(val outcome: HarvestOutcome.Failure) : Exception()

    private companion object {
        const val STAGE_TIMEOUT_MS = 9_000L
        const val OK_APP_KEY = "CIAPPDKGDIHBABABA"
        const val CAPS = "094613584C7F11D18222444553540000,0946135C4C7F11D18222444553540000," +
            "0946135b4c7f11d18222444553540000,0946135E4C7F11D18222444553540000"
        const val CONTENT_TYPE_JSON = "application/json"
        const val CONTENT_TYPE_FORM = "application/x-www-form-urlencoded"
        const val STAGE_AUTH_GUEST = "auth-guest"
        const val STAGE_WIM_START_SESSION = "wim-start-session"
        const val STAGE_OKCALLS_AUTH_TOKEN = "okcalls-auth-token"
        const val STAGE_ANONYM_LOGIN = "anonym-login"
        const val STAGE_START_CONVERSATION = "start-conversation"
    }
}
