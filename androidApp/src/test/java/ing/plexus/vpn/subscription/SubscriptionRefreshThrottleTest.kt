package ing.plexus.vpn.subscription

import ing.plexus.vpn.subscription.SubscriptionRefreshController.Companion.AutomaticSubscriptionRefreshRetryMs
import ing.plexus.vpn.subscription.SubscriptionRefreshController.Companion.LaneTelemetryMigrationRetryMs
import ing.plexus.vpn.subscription.SubscriptionRefreshController.Companion.automaticRefreshThrottled
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionRefreshThrottleTest {
    @Test
    fun `recent ordinary attempt still throttles ordinary refresh`() {
        assertTrue(automaticRefreshThrottled(
            lastAutomaticAttemptAt = NOW - 60_000L,
            lastMigrationAttemptAt = 0L,
            now = NOW,
            laneTelemetryMigrationDue = false,
        ))
    }

    @Test
    fun `first lane migration does not inherit a pre upgrade ordinary attempt`() {
        assertFalse(automaticRefreshThrottled(
            lastAutomaticAttemptAt = NOW - 60_000L,
            lastMigrationAttemptAt = 0L,
            now = NOW,
            laneTelemetryMigrationDue = true,
        ))
    }

    @Test
    fun `lane migration repeats are throttled by their own short gate`() {
        assertTrue(automaticRefreshThrottled(
            lastAutomaticAttemptAt = NOW - 60_000L,
            lastMigrationAttemptAt = NOW - LaneTelemetryMigrationRetryMs + 1L,
            now = NOW,
            laneTelemetryMigrationDue = true,
        ))
    }

    @Test
    fun `lane migration retry opens after its short gate`() {
        assertFalse(automaticRefreshThrottled(
            lastAutomaticAttemptAt = NOW - 60_000L,
            lastMigrationAttemptAt = NOW - LaneTelemetryMigrationRetryMs,
            now = NOW,
            laneTelemetryMigrationDue = true,
        ))
    }

    @Test
    fun `ordinary gate opens after six hours`() {
        assertFalse(automaticRefreshThrottled(
            lastAutomaticAttemptAt = NOW - AutomaticSubscriptionRefreshRetryMs,
            lastMigrationAttemptAt = 0L,
            now = NOW,
            laneTelemetryMigrationDue = false,
        ))
    }

    private companion object {
        const val NOW = 10_000_000_000L
    }
}
