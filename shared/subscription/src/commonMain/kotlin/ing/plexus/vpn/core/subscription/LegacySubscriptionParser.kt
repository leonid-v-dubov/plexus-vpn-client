package ing.plexus.vpn.core.subscription

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Parser for the legacy compatibility subscription body: base64-encoded,
 * newline-separated share links. The signed v2 profile client is a separate
 * phase-3 implementation; this parser exists so the scaffold never treats
 * compatibility input as the future control-plane contract. */
object LegacySubscriptionParser {
    fun isJsonProfileBody(body: String): Boolean = body.trimStart().startsWith("[")

    @OptIn(ExperimentalEncodingApi::class)
    fun shareLinks(body: String): List<String> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()
        val decoded = runCatching {
            Base64.decode(trimmed).decodeToString()
        }.getOrNull() ?: trimmed
        return decoded.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("vless://") }
            .toList()
    }
}
