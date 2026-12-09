package ing.plexus.vpn.vkturnharvest.internal

import ing.plexus.vpn.vkturnharvest.VkTurnCredential
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal object CredentialParser {
    private val json = Json { ignoreUnknownKeys = true }

    sealed interface Result {
        data class Parsed(val credential: VkTurnCredential) : Result
        data class ApiError(val classification: String) : Result
        data class Malformed(val reason: String) : Result
    }

    fun parseStartConversation(body: String, harvestedAtEpochSec: Long): Result {
        val response = try {
            json.decodeFromString(StartConversationResponse.serializer(), body)
        } catch (_: Exception) {
            return Result.Malformed("malformed-json length=${body.length}")
        }
        response.errorCode?.let { code ->
            return Result.ApiError(classifyApiError(code, response.errorMessage))
        }
        val turnServer = response.turnServer
            ?: return Result.Malformed("missing-turn-server length=${body.length}")
        if (turnServer.urls.isEmpty()) {
            return Result.Malformed("empty-turn-urls")
        }
        if (turnServer.urls.any { url -> url.isBlank() || url.any { char -> char.isWhitespace() } || !url.startsWith("turn:") }) {
            return Result.Malformed("unexpected-turn-url-shape count=${turnServer.urls.size}")
        }
        val username = turnServer.username.orEmpty()
        val credential = turnServer.credential.orEmpty()
        if (username.isBlank() || credential.isBlank()) {
            return Result.Malformed("blank-turn-credential-fields")
        }
        val expiresAt = username.substringBefore(':', "").toLongOrNull()
        if (expiresAt == null || expiresAt <= 0L) {
            return Result.Malformed("missing-username-expiry-prefix")
        }
        return Result.Parsed(
            VkTurnCredential(
                urls = turnServer.urls,
                username = username,
                credential = credential,
                expiresAtEpochSec = expiresAt,
                harvestedAtEpochSec = harvestedAtEpochSec,
            ),
        )
    }

    private fun classifyApiError(code: Int, message: String?): String {
        val normalized = message.orEmpty().lowercase()
        return when {
            "captcha" in normalized || "challenge" in normalized -> "challenge-response error=$code"
            "permission" in normalized -> "permission-denied error=$code"
            "missing required parameter" in normalized -> "missing-required-parameter error=$code"
            else -> "api-error-$code"
        }
    }
}

@Serializable
private data class StartConversationResponse(
    @SerialName("turn_server") val turnServer: TurnServer? = null,
    @SerialName("error_code") val errorCode: Int? = null,
    @SerialName("error_msg") val errorMessage: String? = null,
)

@Serializable
private data class TurnServer(
    val urls: List<String> = emptyList(),
    val username: String? = null,
    val credential: String? = null,
)
