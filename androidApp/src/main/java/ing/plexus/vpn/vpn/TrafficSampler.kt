package ing.plexus.vpn.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.net.TrafficStats
import ing.plexus.vpn.core.control.TrafficBucketTotals
import ing.plexus.vpn.storage.TrafficStatsStore
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Samples the traffic-accounting counters while the tunnel is up and folds
 * the deltas into the local bucket store. Two measurement planes feed the
 * classes: xray per-outbound counters split tunnel traffic into proxied and
 * domain-bypass bytes, and Android per-UID counters cover split-tunnel
 * excluded apps that never enter the tunnel. All xray counters restart at
 * zero with the engine and UID counters restart at boot, so every delta is
 * rebase-aware: a counter that moved backwards reseeds at the current value
 * because post-reset bytes are otherwise invisible. Bytes between the last
 * sample and an engine restart are inherently lost, which bounds the error
 * to one sampling interval of traffic. */
class TrafficSampler(
    private val context: Context,
    private val store: TrafficStatsStore,
    private val excludedPackages: () -> Set<String>,
) {
    private var lastProxyUp = -1L
    private var lastProxyDown = -1L
    private var lastDirectUp = -1L
    private var lastDirectDown = -1L
    private val uidBaselines = mutableMapOf<Int, Pair<Long, Long>>()

    fun sampleOnce(metricsPort: Int, nowEpochSec: Long) {
        val engineDelta = readEngineDelta(metricsPort)
        val excludedDelta = readExcludedDelta()
        val total = (engineDelta ?: TrafficBucketTotals()) + excludedDelta
        if (!total.isZero) store.addDelta(nowEpochSec, total)
    }

    private fun readEngineDelta(metricsPort: Int): TrafficBucketTotals? {
        val counters = fetchOutboundCounters(metricsPort) ?: return null
        val delta = TrafficBucketTotals(
            proxyUp = cumulativeDelta(lastProxyUp, counters.proxyUp),
            proxyDown = cumulativeDelta(lastProxyDown, counters.proxyDown),
            directUp = cumulativeDelta(lastDirectUp, counters.directUp),
            directDown = cumulativeDelta(lastDirectDown, counters.directDown),
        )
        lastProxyUp = counters.proxyUp
        lastProxyDown = counters.proxyDown
        lastDirectUp = counters.directUp
        lastDirectDown = counters.directDown
        return delta
    }

    private fun readExcludedDelta(): TrafficBucketTotals {
        val packages = excludedPackages()
        if (packages.isEmpty()) return TrafficBucketTotals()
        var up = 0L
        var down = 0L
        val pm = context.packageManager
        packages.forEach { packageName ->
            val uid = runCatching {
                pm.getPackageInfo(packageName, 0).applicationInfo?.uid
            }.getOrNull() ?: return@forEach
            val rx = TrafficStats.getUidRxBytes(uid).takeIf { it != TrafficStats.UNSUPPORTED.toLong() } ?: return@forEach
            val tx = TrafficStats.getUidTxBytes(uid).takeIf { it != TrafficStats.UNSUPPORTED.toLong() } ?: return@forEach
            val baseline = uidBaselines[uid]
            uidBaselines[uid] = rx to tx
            if (baseline == null) {
                // First sight of the uid inside this tunnel session: only the
                // bytes from now on belong to this session's accounting, so the
                // boot-cumulative counter is a baseline, not a delta.
                return@forEach
            }
            val (baseRx, baseTx) = baseline
            down += if (rx >= baseRx) rx - baseRx else 0L
            up += if (tx >= baseTx) tx - baseTx else 0L
        }
        return TrafficBucketTotals(excludedUp = up, excludedDown = down)
    }

    private fun fetchOutboundCounters(metricsPort: Int): OutboundCounters? {
        val body = httpGetLoopback(metricsPort) ?: return null
        return try {
            val stats = JSONObject(body).optJSONObject("stats") ?: return null
            val outbound = stats.optJSONObject("outbound") ?: return null
            OutboundCounters(
                proxyUp = outbound.counter("proxy", "uplink"),
                proxyDown = outbound.counter("proxy", "downlink"),
                directUp = outbound.counter("direct", "uplink"),
                directDown = outbound.counter("direct", "downlink"),
            )
        } catch (_: org.json.JSONException) {
            null
        }
    }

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

    private data class OutboundCounters(
        val proxyUp: Long,
        val proxyDown: Long,
        val directUp: Long,
        val directDown: Long,
    )

    companion object {
        private const val MetricsTimeoutMs = 2_000

        private fun JSONObject.counter(outboundTag: String, direction: String): Long =
            optJSONObject(outboundTag)?.optLong(direction, 0L) ?: 0L

        /** Delta against a cumulative counter that restarts at zero. A first
         *  observation yields the counter itself because the engine starts at
         *  zero; a backwards move reseeds at the current value. */
        fun cumulativeDelta(previous: Long, current: Long): Long = when {
            previous < 0L -> current
            current >= previous -> current - previous
            else -> current
        }
    }
}
