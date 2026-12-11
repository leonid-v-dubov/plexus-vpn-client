package ing.plexus.vpn.core.control

/** Byte totals of one traffic-accounting bucket, split by traffic class.
 *  [proxy] is traffic relayed through the VPN exit, [direct] is domain-bypass
 *  traffic that entered the tunnel but exited directly, [excluded] is traffic
 *  of per-app split-tunnel exclusions that never entered the tunnel. All
 *  values are plaintext byte volumes; uplink is device-to-network. */
data class TrafficBucketTotals(
    val proxyUp: Long = 0,
    val proxyDown: Long = 0,
    val directUp: Long = 0,
    val directDown: Long = 0,
    val excludedUp: Long = 0,
    val excludedDown: Long = 0,
) {
    val proxyTotal: Long get() = proxyUp + proxyDown
    val bypassTotal: Long get() = directUp + directDown + excludedUp + excludedDown
    val bypassUp: Long get() = directUp + excludedUp
    val bypassDown: Long get() = directDown + excludedDown
    val isZero: Boolean get() = proxyTotal == 0L && bypassTotal == 0L

    operator fun plus(other: TrafficBucketTotals): TrafficBucketTotals = TrafficBucketTotals(
        proxyUp = proxyUp + other.proxyUp,
        proxyDown = proxyDown + other.proxyDown,
        directUp = directUp + other.directUp,
        directDown = directDown + other.directDown,
        excludedUp = excludedUp + other.excludedUp,
        excludedDown = excludedDown + other.excludedDown,
    )
}

enum class TrafficGranularity { QuarterHour, Day, Month }

data class TrafficBucket(
    val startEpochSec: Long,
    val granularity: TrafficGranularity,
    val totals: TrafficBucketTotals,
)

/** Pure bucket arithmetic for the local traffic-consumption accounting. All
 *  alignment math is zoneless: day and month keys are computed by the caller
 *  in local wall-clock space, so a day key is the epoch-second of local
 *  midnight and never needs timezone knowledge inside the merging logic. */
object TrafficBuckets {
    const val QuarterHourSec = 900L

    /** Fine buckets are compacted into days once they end before
     *  (now - QuarterHourRetentionSec); days are compacted into months once
     *  they end before (now - DayRetentionSec). */
    const val QuarterHourRetentionSec = 31L * 86_400L
    const val DayRetentionSec = 92L * 86_400L

    fun alignQuarterHour(epochSec: Long): Long = epochSec - epochSec.floorMod(QuarterHourSec)

    /** Groups quarter-hour buckets into calendar buckets keyed by the
     *  caller-supplied [keyOf] mapping (local day or month start). */
    fun compact(
        buckets: List<TrafficBucket>,
        granularity: TrafficGranularity,
        keyOf: (startEpochSec: Long) -> Long,
    ): List<TrafficBucket> = buckets
        .groupBy { keyOf(it.startEpochSec) }
        .map { (key, group) ->
            TrafficBucket(
                startEpochSec = key,
                granularity = granularity,
                totals = group.fold(TrafficBucketTotals()) { acc, bucket -> acc + bucket.totals },
            )
        }
        .sortedBy { it.startEpochSec }

    /** Aggregates consecutive buckets into chart bars covering [barCount]
     *  equal-width time slots ending at [endEpochSec], oldest first. Slots
     *  without data yield zero bars so the chart X axis stays wall-clock
     *  truthful. */
    fun toChartBars(
        buckets: List<TrafficBucket>,
        startEpochSec: Long,
        endEpochSec: Long,
        barCount: Int,
    ): List<TrafficBucketTotals> {
        require(barCount > 0 && endEpochSec > startEpochSec)
        val spanSec = endEpochSec - startEpochSec
        val bars = MutableList(barCount) { TrafficBucketTotals() }
        buckets.forEach { bucket ->
            val first = ((bucket.startEpochSec - startEpochSec) * barCount / spanSec).toInt()
            if (first in 0 until barCount) {
                bars[first] = bars[first] + bucket.totals
            }
        }
        return bars
    }

    private fun Long.floorMod(divisor: Long): Long = ((this % divisor) + divisor) % divisor
}
