package ing.plexus.vpn.vpn

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Reader for xray's loopback-only outbound byte counters. The counters are
 * cumulative for the lifetime of one engine process and are split by the
 * config's outbound tags, which makes them the authoritative local boundary
 * between traffic sent to the VPN exit and traffic xray released directly. */
object XrayOutboundMetrics {
    data class Counters(
        val proxyUp: Long,
        val proxyDown: Long,
        val directUp: Long,
        val directDown: Long,
    )

    fun fetch(metricsPort: Int): Counters? {
        val body = httpGetLoopback(metricsPort) ?: return null
        return parse(body)
    }

    internal fun parse(body: String): Counters? = runCatching {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
        val stats = root["stats"] as? JsonObject ?: return@runCatching null
        val outbound = stats["outbound"] as? JsonObject ?: return@runCatching null
        Counters(
            proxyUp = outbound.counter("proxy", "uplink"),
            proxyDown = outbound.counter("proxy", "downlink"),
            directUp = outbound.counter("direct", "uplink"),
            directDown = outbound.counter("direct", "downlink"),
        )
    }.getOrNull()

    /** Minimal HTTP/1.0 GET over a raw loopback socket. The xray metrics
     * endpoint serves plaintext expvar on 127.0.0.1 only; a raw socket keeps
     * the read independent of the platform cleartext policy, which otherwise
     * silently blocks HttpURLConnection even for loopback. Nothing here ever
     * leaves the device. Returns the response body on a 200 status, else null. */
    private fun httpGetLoopback(metricsPort: Int): String? = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), metricsPort), MetricsTimeoutMs)
            socket.soTimeout = MetricsTimeoutMs
            val out = socket.getOutputStream()
            out.write("GET /debug/vars HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val statusLine = raw.substringBefore("\r\n")
            if (!statusLine.contains(" 200")) return@runCatching null
            raw.substringAfter("\r\n\r\n", "").takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun JsonObject.counter(outboundTag: String, direction: String): Long =
        ((get(outboundTag) as? JsonObject)?.get(direction) as? JsonPrimitive)?.longOrNull ?: 0L

    private const val MetricsTimeoutMs = 2_000
}
