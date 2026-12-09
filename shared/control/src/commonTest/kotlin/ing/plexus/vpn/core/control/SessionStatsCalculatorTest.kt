package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionStatsCalculatorTest {
    @Test
    fun computesUptimeAndTrafficDeltas() {
        val totals = SessionStatsCalculator.totals(
            startedAtSeconds = 100,
            downloadBytesAtStart = 1_000,
            uploadBytesAtStart = 500,
            nowSeconds = 160,
            currentDownloadBytes = 3_500,
            currentUploadBytes = 1_300,
        )

        assertEquals(60, totals.uptimeSeconds)
        assertEquals(2_500, totals.downloadBytes)
        assertEquals(800, totals.uploadBytes)
    }

    @Test
    fun clampsClockAndCounterResetsInsteadOfGoingNegative() {
        val totals = SessionStatsCalculator.totals(
            startedAtSeconds = 100,
            downloadBytesAtStart = 1_000,
            uploadBytesAtStart = 500,
            nowSeconds = 90,
            currentDownloadBytes = 20,
            currentUploadBytes = 10,
        )

        assertEquals(0, totals.uptimeSeconds)
        assertEquals(0, totals.downloadBytes)
        assertEquals(0, totals.uploadBytes)
    }

    @Test
    fun unsupportedCountersStayUnknown() {
        val totals = SessionStatsCalculator.totals(
            startedAtSeconds = 100,
            downloadBytesAtStart = null,
            uploadBytesAtStart = null,
            nowSeconds = 110,
            currentDownloadBytes = null,
            currentUploadBytes = null,
        )

        assertEquals(10, totals.uptimeSeconds)
        assertNull(totals.downloadBytes)
        assertNull(totals.uploadBytes)
    }
}
