package ing.plexus.vpn.reliability

/** Pure restore policy. Keeping these decisions away from Android services makes
 * the explicit-off/pause/backoff contract testable without a device. */
internal object VpnRestorePlanner {
    internal enum class Decision {
        Start,
        SkipDesiredOff,
        SkipPaused,
        SkipAlreadyActive,
        SkipBackoff,
        SkipNeverConnected,
        SkipNoConfig,
        SkipOffline,
    }

    fun preConfigDecision(
        nowEpochMs: Long,
        desiredConnected: Boolean,
        pauseUntilEpochMs: Long,
        tunnelActive: Boolean,
        nextRestoreAtEpochMs: Long,
        sessionWasConnected: Boolean,
        physicalNetworkPresent: Boolean = true,
    ): Decision? = when {
        !desiredConnected -> Decision.SkipDesiredOff
        !sessionWasConnected -> Decision.SkipNeverConnected
        pauseUntilEpochMs > nowEpochMs -> Decision.SkipPaused
        tunnelActive -> Decision.SkipAlreadyActive
        nextRestoreAtEpochMs > nowEpochMs -> Decision.SkipBackoff
        // A job deadline can force evaluation while the device still has no
        // network at all; starting a doomed full-inventory sweep then only
        // burns radio and poisons failure evidence.
        !physicalNetworkPresent -> Decision.SkipOffline
        else -> null
    }

    fun decision(
        nowEpochMs: Long,
        desiredConnected: Boolean,
        pauseUntilEpochMs: Long,
        tunnelActive: Boolean,
        nextRestoreAtEpochMs: Long,
        sessionWasConnected: Boolean,
        hasStartConfig: Boolean,
        physicalNetworkPresent: Boolean = true,
    ): Decision = preConfigDecision(
        nowEpochMs = nowEpochMs,
        desiredConnected = desiredConnected,
        pauseUntilEpochMs = pauseUntilEpochMs,
        tunnelActive = tunnelActive,
        nextRestoreAtEpochMs = nextRestoreAtEpochMs,
        sessionWasConnected = sessionWasConnected,
        physicalNetworkPresent = physicalNetworkPresent,
    ) ?: if (hasStartConfig) Decision.Start else Decision.SkipNoConfig

    fun retryDelayMs(attempt: Int, nightMode: Boolean): Long {
        val first = if (nightMode) NightFirstRetryMs else FirstRetryMs
        // Shift bound keeps the staircase doubling until MaxRetryMs caps it:
        // 15s << 7 already exceeds 30min, so later attempts all sit on the cap.
        val shift = (attempt - 1).coerceIn(0, 7)
        return (first shl shift).coerceAtMost(MaxRetryMs)
    }

    // The failed connect sweep already spreads load across its many candidates
    // and timeouts, so a fast first retry costs the infrastructure almost
    // nothing while the user-perceived outage is dominated by this delay.
    // Later attempts still double up to MaxRetryMs, which is what protects the
    // fleet in a real server-side incident.
    private const val FirstRetryMs = 15_000L
    private const val NightFirstRetryMs = 5 * 60_000L
    private const val MaxRetryMs = 30 * 60_000L
    internal const val NoConfigRetryMs = 30 * 60_000L
}
