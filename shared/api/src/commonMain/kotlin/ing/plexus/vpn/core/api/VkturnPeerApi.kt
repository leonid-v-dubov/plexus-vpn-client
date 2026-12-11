package ing.plexus.vpn.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** POST-capable boundary for the vkturn device-peer mint endpoint. Same
 * platform-edge contract as [SubscriptionTransport]: strict platform TLS
 * validation and no redirect following stay with the implementation. */
fun interface VkturnMintTransport {
    fun POST(url: String, jsonBody: String): SubscriptionTransportResult
}

/** Server-supplied AWG parameters of a minted vkturn device peer. The edge
 * endpoint is deliberately absent (the client inserts its local shim address
 * when assembling the tunnel configuration). `h1`..`h4` are unsigned 32-bit
 * magic headers carried as Long because values can exceed Int.MAX_VALUE. */
data class VkturnPeerParams(
    val address: String,
    val serverPublicKey: String,
    val jc: Int? = null,
    val jmin: Int? = null,
    val jmax: Int? = null,
    val s1: Int? = null,
    val s2: Int? = null,
    val h1: Long? = null,
    val h2: Long? = null,
    val h3: Long? = null,
    val h4: Long? = null,
    val mtu: Int,
    val persistentKeepalive: Int,
)

enum class VkturnMintError {
    InvalidUrl,
    SecureConnectionFailed,
    NetworkUnavailable,
    /** 404 — the subscription token is dead. */
    TokenUnknown,
    /** 400 — the mint body was rejected. */
    RequestMalformed,
    /** 502 — mint upstream trouble. */
    GatewayUnavailable,
    /** Any other non-2xx status. */
    HttpRejected,
    MalformedResponse,
}

sealed interface VkturnMintResult {
    data class Success(val params: VkturnPeerParams) : VkturnMintResult
    data class Failure(val error: VkturnMintError, val status: Int? = null) : VkturnMintResult
}

/** Mints a per-device AWG peer for the vkturn fallback against the
 * subscription-token endpoint (`<subscriptionUrl>/vkturn-peer`). Response
 * validation is strict: unknown fields are ignored, absent optional
 * obfuscation ints stay null, but a malformed present value or a missing
 * required field rejects the whole response. Failures carry error kinds only —
 * never response bodies, keys or device identifiers. */
class VkturnPeerApi(private val transport: VkturnMintTransport) {
    private val json = Json { ignoreUnknownKeys = true }

    fun mint(subscriptionUrl: String, deviceId: String, publicKey: String): VkturnMintResult {
        val body = buildJsonObject {
            put("deviceId", deviceId)
            put("publicKey", publicKey)
        }.toString()
        return when (val result = transport.POST(subscriptionUrl + MintPathSuffix, body)) {
            is SubscriptionTransportResult.Failure -> VkturnMintResult.Failure(result.toMintError())
            is SubscriptionTransportResult.Success -> parsePeerParams(result.response.body)
                ?.let { VkturnMintResult.Success(it) }
                ?: VkturnMintResult.Failure(VkturnMintError.MalformedResponse)
        }
    }

    private fun SubscriptionTransportResult.Failure.toMintError(): VkturnMintError = when (kind) {
        SubscriptionTransportFailureKind.InvalidUrl -> VkturnMintError.InvalidUrl
        SubscriptionTransportFailureKind.Tls -> VkturnMintError.SecureConnectionFailed
        SubscriptionTransportFailureKind.Network -> VkturnMintError.NetworkUnavailable
        SubscriptionTransportFailureKind.Http -> when (status) {
            400 -> VkturnMintError.RequestMalformed
            404 -> VkturnMintError.TokenUnknown
            502 -> VkturnMintError.GatewayUnavailable
            else -> VkturnMintError.HttpRejected
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun parsePeerParams(body: String): VkturnPeerParams? = try {
        val root = json.parseToJsonElement(body).jsonObject
        if (root.requiredInt("version") != 1) return null
        val address = root.requiredString("address")
        if (!addressPattern.matches(address)) return null
        val serverPublicKey = root.requiredString("serverPublicKey")
        if (!isX25519Key(serverPublicKey)) return null
        VkturnPeerParams(
            address = address,
            serverPublicKey = serverPublicKey,
            jc = root.optionalInt("jc"),
            jmin = root.optionalInt("jmin"),
            jmax = root.optionalInt("jmax"),
            s1 = root.optionalInt("s1"),
            s2 = root.optionalInt("s2"),
            h1 = root.optionalUInt32("h1"),
            h2 = root.optionalUInt32("h2"),
            h3 = root.optionalUInt32("h3"),
            h4 = root.optionalUInt32("h4"),
            mtu = root.optionalInt("mtu")?.takeIf { it in 576..1500 } ?: DefaultMtu,
            persistentKeepalive = root.optionalInt("persistentKeepalive")
                ?.takeIf { it in 0..600 } ?: DefaultKeepaliveSeconds,
        )
    } catch (_: MalformedResponseException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private fun JsonObject.requiredString(name: String): String {
        val primitive = this[name] as? JsonPrimitive ?: throw MalformedResponseException
        if (!primitive.isString) throw MalformedResponseException
        return primitive.content.takeIf { it.isNotBlank() } ?: throw MalformedResponseException
    }

    private fun JsonObject.requiredInt(name: String): Int {
        val element = this[name] ?: throw MalformedResponseException
        if (element is JsonNull || element !is JsonPrimitive || element.isString) {
            throw MalformedResponseException
        }
        return element.content.toIntOrNull() ?: throw MalformedResponseException
    }

    private fun JsonObject.optionalInt(name: String): Int? {
        val element = this[name] ?: return null
        if (element is JsonNull) return null
        if (element !is JsonPrimitive || element.isString) throw MalformedResponseException
        return element.content.toIntOrNull() ?: throw MalformedResponseException
    }

    private fun JsonObject.optionalUInt32(name: String): Long? {
        val element = this[name] ?: return null
        if (element is JsonNull) return null
        if (element !is JsonPrimitive || element.isString) throw MalformedResponseException
        val value = element.content.toLongOrNull() ?: throw MalformedResponseException
        if (value !in 0..UInt32Max) throw MalformedResponseException
        return value
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun isX25519Key(value: String): Boolean =
        x25519KeyPattern.matches(value) &&
            runCatching { Base64.decode(value).size == X25519KeyBytes }.getOrDefault(false)

    private object MalformedResponseException : Exception()

    companion object {
        private const val MintPathSuffix = "/vkturn-peer"
        private const val X25519KeyBytes = 32
        private const val UInt32Max = 4294967295L
        const val DefaultMtu = 880
        const val DefaultKeepaliveSeconds = 25
        private val addressPattern = Regex("""\d+\.\d+\.\d+\.\d+/\d+""")
        private val x25519KeyPattern = Regex("[A-Za-z0-9+/]{43}=")
    }
}
