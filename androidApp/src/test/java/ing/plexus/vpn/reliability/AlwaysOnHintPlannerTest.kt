package ing.plexus.vpn.reliability

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlwaysOnHintPlannerTest {
    private val now = 1_700_000_000_000L

    @Test
    fun `confirmed disabled always-on with a working session shows the hint`() {
        assertTrue(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = false,
                sessionWasConnected = true,
                dismissCount = 0,
                lastDismissAtEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `enabled always-on never shows the hint`() {
        assertFalse(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = true,
                sessionWasConnected = true,
                dismissCount = 0,
                lastDismissAtEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `unobserved state never nags`() {
        assertFalse(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = null,
                sessionWasConnected = true,
                dismissCount = 0,
                lastDismissAtEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `users without a working session are not prompted`() {
        assertFalse(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = false,
                sessionWasConnected = false,
                dismissCount = 0,
                lastDismissAtEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `first dismissal hides the hint for the cooldown`() {
        assertFalse(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = false,
                sessionWasConnected = true,
                dismissCount = 1,
                lastDismissAtEpochMs = now - AlwaysOnHintPlanner.DismissCooldownMs + 60_000L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `hint returns once after the cooldown`() {
        assertTrue(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = false,
                sessionWasConnected = true,
                dismissCount = 1,
                lastDismissAtEpochMs = now - AlwaysOnHintPlanner.DismissCooldownMs - 60_000L,
                nowEpochMs = now,
            ),
        )
    }

    @Test
    fun `second dismissal retires the hint permanently`() {
        assertFalse(
            AlwaysOnHintPlanner.shouldShow(
                alwaysOnEnabled = false,
                sessionWasConnected = true,
                dismissCount = AlwaysOnHintPlanner.MaxDismissals,
                lastDismissAtEpochMs = 0L,
                nowEpochMs = now,
            ),
        )
    }
}
