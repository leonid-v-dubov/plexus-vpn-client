package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrafficBucketsTest {

    @Test
    fun quarterHourAlignmentSnapsToGrid() {
        assertEquals(0L, TrafficBuckets.alignQuarterHour(0))
        assertEquals(0L, TrafficBuckets.alignQuarterHour(899))
        assertEquals(900L, TrafficBuckets.alignQuarterHour(900))
        assertEquals(900L, TrafficBuckets.alignQuarterHour(901))
        assertEquals(86_400L - 900L, TrafficBuckets.alignQuarterHour(86_400L - 1))
    }

    @Test
    fun totalsAccumulateAcrossClasses() {
        val a = TrafficBucketTotals(proxyUp = 1, proxyDown = 2, directUp = 4, directDown = 8)
        val b = TrafficBucketTotals(proxyUp = 16, excludedUp = 32, excludedDown = 64)
        val sum = a + b
        assertEquals(17, sum.proxyUp)
        assertEquals(32 + 4, sum.bypassUp)
        assertEquals(64 + 8, sum.bypassDown)
        assertEquals(96 + 12, sum.bypassTotal)
    }

    @Test
    fun compactionGroupsByCallerKey() {
        val quarterHours = listOf(
            TrafficBucket(0, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 10)),
            TrafficBucket(900, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 20)),
            TrafficBucket(86_400, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 40)),
        )
        val days = TrafficBuckets.compact(quarterHours, TrafficGranularity.Day) { it - it % 86_400 }
        assertEquals(2, days.size)
        assertEquals(30, days[0].totals.proxyDown)
        assertEquals(40, days[1].totals.proxyDown)
        assertEquals(TrafficGranularity.Day, days[0].granularity)
    }

    @Test
    fun chartBarsKeepWallClockSlots() {
        val buckets = listOf(
            TrafficBucket(900, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 100)),
            TrafficBucket(2700, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 300)),
        )
        val bars = TrafficBuckets.toChartBars(buckets, startEpochSec = 0, endEpochSec = 3600, barCount = 4)
        assertEquals(4, bars.size)
        assertEquals(100, bars[1].proxyDown)
        assertEquals(0, bars[2].proxyDown)
        assertEquals(300, bars[3].proxyDown)
        assertTrue(bars[0].isZero)
    }

    @Test
    fun chartBarsDropOutOfWindowData() {
        val buckets = listOf(
            TrafficBucket(10_000, TrafficGranularity.QuarterHour, TrafficBucketTotals(proxyDown = 100)),
        )
        val bars = TrafficBuckets.toChartBars(buckets, startEpochSec = 0, endEpochSec = 3600, barCount = 4)
        assertTrue(bars.all { it.isZero })
    }
}
