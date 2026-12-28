package ing.plexus.vpn.reliability

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnRestorePlannerTest {
    @Test
    fun `explicit user off is never restored`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = false,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipDesiredOff, decision)
    }

    @Test
    fun `active pause suppresses restore even when desired state is connected`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 20_000L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipPaused, decision)
    }

    @Test
    fun `expired pause allows restore`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 20_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 20_000L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.Start, decision)
    }

    @Test
    fun `process birth with durable connected intent restores immediately`() {
        // Regression coverage for the Motorola idle-kill chain: the platform
        // recreated the process within seconds, but the tunnel waited minutes
        // because only jobs/alarms evaluated durable intent. Process birth is
        // therefore a restore trigger in its own right.
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.Start, decision)
    }

    @Test
    fun `active tunnel is not started a second time`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = true,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipAlreadyActive, decision)
    }

    @Test
    fun `future retry backoff suppresses watchdog restore`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 20_000L,
            sessionWasConnected = true,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipBackoff, decision)
    }

    @Test
    fun `missing encrypted config does not start service`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = false,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipNoConfig, decision)
    }

    @Test
    fun `offline device defers restore instead of starting a doomed sweep`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
            physicalNetworkPresent = false,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipOffline, decision)
    }

    @Test
    fun `present physical network still restores`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
            physicalNetworkPresent = true,
        )

        assertEquals(VpnRestorePlanner.Decision.Start, decision)
    }

    @Test
    fun `explicit user off wins over the offline check`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = false,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = true,
            hasStartConfig = true,
            physicalNetworkPresent = false,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipDesiredOff, decision)
    }

    @Test
    fun `first attempt that never connected is not restored silently`() {
        val decision = VpnRestorePlanner.decision(
            nowEpochMs = 10_000L,
            desiredConnected = true,
            pauseUntilEpochMs = 0L,
            tunnelActive = false,
            nextRestoreAtEpochMs = 0L,
            sessionWasConnected = false,
            hasStartConfig = true,
        )

        assertEquals(VpnRestorePlanner.Decision.SkipNeverConnected, decision)
    }

    @Test
    fun `retry backoff doubles and caps without tight restart loop`() {
        assertEquals(15_000L, VpnRestorePlanner.retryDelayMs(attempt = 1, nightMode = false))
        assertEquals(30_000L, VpnRestorePlanner.retryDelayMs(attempt = 2, nightMode = false))
        assertEquals(60_000L, VpnRestorePlanner.retryDelayMs(attempt = 3, nightMode = false))
        assertEquals(240_000L, VpnRestorePlanner.retryDelayMs(attempt = 5, nightMode = false))
        assertEquals(1_800_000L, VpnRestorePlanner.retryDelayMs(attempt = 8, nightMode = false))
        assertEquals(1_800_000L, VpnRestorePlanner.retryDelayMs(attempt = 12, nightMode = false))
        assertEquals(300_000L, VpnRestorePlanner.retryDelayMs(attempt = 1, nightMode = true))
        assertEquals(1_800_000L, VpnRestorePlanner.retryDelayMs(attempt = 4, nightMode = true))
    }
}
