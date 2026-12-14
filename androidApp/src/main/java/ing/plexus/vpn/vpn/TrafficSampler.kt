package ing.plexus.vpn.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.net.TrafficStats
import ing.plexus.vpn.core.control.TrafficBucketTotals
import ing.plexus.vpn.storage.TrafficStatsStore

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
        val counters = XrayOutboundMetrics.fetch(metricsPort) ?: return null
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

    companion object {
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
