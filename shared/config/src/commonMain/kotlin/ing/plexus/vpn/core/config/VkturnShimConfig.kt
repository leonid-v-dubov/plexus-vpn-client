package ing.plexus.vpn.core.config

import ing.plexus.vpn.core.domain.VkturnMetadata
import ing.plexus.vpn.core.domain.VkturnTerminator
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Deterministic assembly of the gomobile `turnvkmobile` shim configuration
 * (`{"turn","secret","peer","streams",...}`). The terminator secret is
 * credential material exactly like the subscription document it rides in:
 * the emitted JSON lives in process memory only, never in logs or files. */
object VkturnShimConfig {
    /** One reachable TURN endpoint picked from a harvested credential's url
     * list. Plain UDP `turn:` entries are preferred because the transport's
     * wire shape is call-shaped UDP; TCP and TLS entries remain fallbacks. */
    data class TurnTarget(
        val server: String,
        val useTls: Boolean = false,
        val useTcp: Boolean = false,
        val sni: String? = null,
    )

    fun selectTurnTarget(urls: List<String>): TurnTarget? {
        val parsed = urls.mapNotNull(::parseTurnUrl)
        return parsed.firstOrNull { !it.useTls && !it.useTcp }
            ?: parsed.firstOrNull { it.useTcp }
            ?: parsed.firstOrNull()
    }

    fun buildShimConfigJson(
        metadata: VkturnMetadata,
        terminator: VkturnTerminator,
        target: TurnTarget,
        debugLog: Boolean = false,
    ): String = buildJsonObject {
        put("turn", JsonPrimitive(target.server))
        put("secret", JsonPrimitive(metadata.secret))
        put("peer", JsonPrimitive(terminator.host + ":" + terminator.port))
        put("streams", JsonPrimitive(metadata.streams))
        if (target.useTls) {
            put("turn_tls", JsonPrimitive(true))
            target.sni?.let { put("turn_sni", JsonPrimitive(it)) }
        }
        if (target.useTcp) put("turn_tcp", JsonPrimitive(true))
        if (debugLog) put("debug_log", JsonPrimitive(true))
    }.toString()

    internal fun parseTurnUrl(url: String): TurnTarget? {
        val trimmed = url.trim()
        val useTls = trimmed.startsWith("turns:")
        if (!useTls && !trimmed.startsWith("turn:")) return null
        val withoutScheme = trimmed.substringAfter(':')
        val hostPort = withoutScheme.substringBefore('?')
        val query = withoutScheme.substringAfter('?', "")
        val host = hostPort.substringBeforeLast(':', "")
        val port = hostPort.substringAfterLast(':', "").toIntOrNull()
        if (host.isBlank() || port == null || port !in 1..65535) return null
        val useTcp = query.split('&').any { it.trim() == "transport=tcp" }
        return TurnTarget(
            server = hostPort,
            useTls = useTls,
            useTcp = !useTls && useTcp,
            sni = if (useTls) host else null,
        )
    }
}
