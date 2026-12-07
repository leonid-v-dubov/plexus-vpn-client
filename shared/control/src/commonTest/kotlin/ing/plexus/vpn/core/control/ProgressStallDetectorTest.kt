package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProgressStallDetectorTest {
    @Test
    fun firstSampleOnlyStartsTheClock() {
        val detector = ProgressStallDetector()

        assertFalse(detector.isStalled(downloadedBytes = 0, nowMs = 1_000, stallAfterMs = 90_000))
        assertFalse(detector.isStalled(downloadedBytes = 0, nowMs = 90_999, stallAfterMs = 90_000))
        assertTrue(detector.isStalled(downloadedBytes = 0, nowMs = 91_000, stallAfterMs = 90_000))
    }

    @Test
    fun byteProgressResetsTheStallWindow() {
        val detector = ProgressStallDetector()

        assertFalse(detector.isStalled(100, 0, 90_000))
        assertFalse(detector.isStalled(100, 80_000, 90_000))
        assertFalse(detector.isStalled(200, 80_000, 90_000))
        assertFalse(detector.isStalled(200, 169_999, 90_000))
        assertTrue(detector.isStalled(200, 170_000, 90_000))
    }

    @Test
    fun regressedBytesAreTreatedAsANewDownloadPosition() {
        val detector = ProgressStallDetector()

        assertFalse(detector.isStalled(500, 0, 90_000))
        assertFalse(detector.isStalled(100, 95_000, 90_000))
        assertFalse(detector.isStalled(100, 150_000, 90_000))
    }

    @Test
    fun backwardsClockRestartsTheWindowInsteadOfStalling() {
        val detector = ProgressStallDetector()

        assertFalse(detector.isStalled(100, 100_000, 90_000))
        assertFalse(detector.isStalled(100, 10_000, 90_000))
        assertFalse(detector.isStalled(100, 99_999, 90_000))
        assertTrue(detector.isStalled(100, 100_000, 90_000))
    }
}
