package ing.plexus.vpn.telemetry

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityPromptPolicyTest {

    private val dayMs = 24L * 60L * 60L * 1000L
    private val now = 1_800_000_000_000L

    private fun decide(
        reportingEnabled: Boolean = false,
        userInteracted: Boolean = false,
        launchCount: Int = 2,
        shownCount: Int = 0,
        lastShownAtMs: Long = 0L,
        nowMs: Long = now,
    ): Boolean = AvailabilityPromptPolicy.shouldShow(
        reportingEnabled = reportingEnabled,
        userInteracted = userInteracted,
        launchCount = launchCount,
        shownCount = shownCount,
        lastShownAtMs = lastShownAtMs,
        nowMs = nowMs,
    )

    @Test
    fun `first launch never shows the prompt`() {
        assertFalse(decide(launchCount = 1))
        assertFalse(decide(launchCount = 0))
    }

    @Test
    fun `second launch shows the prompt when reporting is off and never asked`() {
        assertTrue(decide(launchCount = 2))
        assertTrue(decide(launchCount = 5))
    }

    @Test
    fun `enabled reporting suppresses the prompt`() {
        assertFalse(decide(reportingEnabled = true, launchCount = 10))
    }

    @Test
    fun `explicit user choice suppresses the prompt forever`() {
        assertFalse(decide(userInteracted = true, launchCount = 10))
    }

    @Test
    fun `after first decline the repeat waits thirty days`() {
        val firstShownAt = now - 10L * dayMs
        assertFalse(decide(shownCount = 1, lastShownAtMs = firstShownAt, launchCount = 12))
    }

    @Test
    fun `after thirty days the prompt repeats exactly once`() {
        val firstShownAt = now - 31L * dayMs
        assertTrue(decide(shownCount = 1, lastShownAtMs = firstShownAt, launchCount = 12))
    }

    @Test
    fun `the second show is the last one`() {
        val secondShownAt = now - 60L * dayMs
        assertFalse(decide(shownCount = 2, lastShownAtMs = secondShownAt, launchCount = 30))
    }

    @Test
    fun `boundary at exactly thirty days allows the repeat`() {
        val firstShownAt = now - AvailabilityPromptPolicy.RepeatIntervalMs
        assertTrue(decide(shownCount = 1, lastShownAtMs = firstShownAt, launchCount = 4))
    }
}
