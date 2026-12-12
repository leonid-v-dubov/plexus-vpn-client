package ing.plexus.vpn.core.config

import ing.plexus.vpn.core.domain.VkturnMetadata
import ing.plexus.vpn.core.domain.VkturnTerminator
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Deterministic assembly of the gomobile `turnvkmobile` shim configuration
 * (`{"turn","secret","kid","certfp","peer","streams",...}`). The per-user
 * secret is credential material exactly like the subscription document it
 * rides in: the emitted JSON lives in process memory only, never in logs or
 * files. `certfp` pins the terminator's media certificate so even a leaked
 * per-user secret does not enable relay-path session termination. */
object VkturnShimConfig {
    /** Datagram carrier toward the terminator. [Turn] rides the harvested
     * TURN relay allocation; [DirectUdp] reaches the terminator without any
     * relay or credential — cheap and fast-failing, but dead wherever plain
     * UDP to the terminator host is filtered, so it sorts as the first cheap
     * attempt inside the same-exit vkturn class. */
    enum class VkturnCarrier { Turn, DirectUdp }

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
        target: TurnTarget?,
        debugLog: Boolean = false,
        carrier: VkturnCarrier = VkturnCarrier.Turn,
    ): String = buildJsonObject {
        require(carrier != VkturnCarrier.Turn || target != null) { "turn carrier requires a target" }
        if (target != null) {
            put("turn", JsonPrimitive(target.server))
            if (target.useTls) {
                put("turn_tls", JsonPrimitive(true))
                target.sni?.let { put("turn_sni", JsonPrimitive(it)) }
            }
            if (target.useTcp) put("turn_tcp", JsonPrimitive(true))
        }
        put("secret", JsonPrimitive(metadata.userSecret))
        if (metadata.kid.isNotEmpty()) put("kid", JsonPrimitive(metadata.kid))
        if (terminator.certFingerprint.isNotEmpty()) {
            put("certfp", JsonPrimitive(terminator.certFingerprint))
        }
        put("peer", JsonPrimitive(terminator.host + ":" + terminator.port))
        put("streams", JsonPrimitive(metadata.streams))
        if (carrier == VkturnCarrier.DirectUdp) put("carrier", JsonPrimitive("directudp"))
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
        val ipv4 = parseIpv4Literal(host) ?: return null
        if (allowedRelayPrefixes.none { it.contains(ipv4) }) return null
        val useTcp = query.split('&').any { it.trim() == "transport=tcp" }
        return TurnTarget(
            server = hostPort,
            useTls = useTls,
            useTcp = !useTls && useTcp,
            sni = if (useTls) host else null,
        )
    }

    /** VK-operated relay space (AS47764, LLC VK) measured serving call-shaped
     * TURN allocations: `91.231.132.0/22` (VK Services) and `193.203.40.0/22`
     * (Odnoklassniki front), per docs/vkturn-measurements.md. Harvested urls
     * are untrusted input — a hostile harvest response (injected webview
     * script, poisoned cache, MITM of the harvest channel) could otherwise
     * steer tunnel datagrams through an attacker-controlled relay and leak
     * the client↔terminator address pair. Only ipv4 literals inside these
     * prefixes are accepted; hostnames, ipv6 and foreign networks fail
     * closed — a future legitimate relay family is one measured line away,
     * while a miss means the turn carrier simply never starts. */
    private val allowedRelayPrefixes = listOf("91.231.132.0/22", "193.203.40.0/22").map { cidr ->
        val network = cidr.substringBefore('/')
        val bits = cidr.substringAfter('/').toInt()
        Ipv4Prefix(parseIpv4Literal(network) ?: error("bad prefix literal $network"), bits)
    }

    private class Ipv4Prefix(network: Int, bits: Int) {
        private val mask: Int = if (bits == 0) 0 else (-1 shl (32 - bits))
        private val networkBits: Int = network and mask

        fun contains(address: Int): Boolean = address and mask == networkBits
    }

    /** Strict dotted-decimal ipv4 literal, no octal/hex/leading-zero games:
     * parser differentials are exactly what a hostile url would explore. */
    private fun parseIpv4Literal(host: String): Int? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        var address = 0
        for (part in parts) {
            if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
            if (part.length > 1 && part[0] == '0') return null
            val octet = part.toIntOrNull() ?: return null
            if (octet > 255) return null
            address = address shl 8 or octet
        }
        return address
    }
}
