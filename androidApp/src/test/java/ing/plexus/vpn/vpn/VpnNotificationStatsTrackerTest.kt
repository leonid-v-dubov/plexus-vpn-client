package ing.plexus.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpnNotificationStatsTrackerTest {
    @Test
    fun ratesAndTotalsComeFromSessionCounterDeltas() {
        val tracker = VpnNotificationStatsTracker(startedAtElapsedMs = 10_000L)

        val first = tracker.sample(counters(proxyDown = 1_000L, proxyUp = 500L), nowElapsedMs = 11_000L)
        assertEquals(1L, first.uptimeSeconds)
        assertNull(first.downloadBytesPerSecond)
        assertNull(first.uploadBytesPerSecond)
        assertEquals(1_000L, first.downloadedBytes)

        val second = tracker.sample(counters(proxyDown = 5_000L, proxyUp = 1_500L), nowElapsedMs = 13_000L)
        assertEquals(3L, second.uptimeSeconds)
        assertEquals(2_000L, second.downloadBytesPerSecond)
        assertEquals(500L, second.uploadBytesPerSecond)
        assertEquals(5_000L, second.downloadedBytes)
    }

    @Test
    fun counterResetKeepsSessionTotalAndRebasesRates() {
        val tracker = VpnNotificationStatsTracker(startedAtElapsedMs = 0L)
        tracker.sample(counters(proxyDown = 5_000L, proxyUp = 1_000L), nowElapsedMs = 1_000L)

        val reset = tracker.sample(counters(proxyDown = 100L, proxyUp = 1_100L), nowElapsedMs = 2_000L)
        assertNull(reset.downloadBytesPerSecond)
        assertEquals(100L, reset.uploadBytesPerSecond)
        assertEquals(5_100L, reset.downloadedBytes)

        val rebased = tracker.sample(counters(proxyDown = 300L, proxyUp = 1_300L), nowElapsedMs = 3_000L)
        assertEquals(200L, rebased.downloadBytesPerSecond)
        assertEquals(5_300L, rebased.downloadedBytes)
    }

    @Test
    fun missingMetricsKeepTheLastTotalButDoNotReuseStaleRates() {
        val tracker = VpnNotificationStatsTracker(startedAtElapsedMs = 0L)
        tracker.sample(counters(proxyDown = 2_000L, proxyUp = 1_000L), nowElapsedMs = 1_000L)
        tracker.sample(counters(proxyDown = 4_000L, proxyUp = 2_000L), nowElapsedMs = 2_000L)

        val missing = tracker.sample(counters = null, nowElapsedMs = 3_000L)
        assertNull(missing.downloadBytesPerSecond)
        assertNull(missing.uploadBytesPerSecond)
        assertEquals(4_000L, missing.downloadedBytes)
    }

    private fun counters(proxyDown: Long, proxyUp: Long) = XrayOutboundMetrics.Counters(
        proxyUp = proxyUp,
        proxyDown = proxyDown,
        directUp = 0L,
        directDown = 0L,
    )
}
