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
    }

    fun preConfigDecision(
        nowEpochMs: Long,
        desiredConnected: Boolean,
        pauseUntilEpochMs: Long,
        tunnelActive: Boolean,
        nextRestoreAtEpochMs: Long,
        sessionWasConnected: Boolean,
    ): Decision? = when {
        !desiredConnected -> Decision.SkipDesiredOff
        !sessionWasConnected -> Decision.SkipNeverConnected
        pauseUntilEpochMs > nowEpochMs -> Decision.SkipPaused
        tunnelActive -> Decision.SkipAlreadyActive
        nextRestoreAtEpochMs > nowEpochMs -> Decision.SkipBackoff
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
    ): Decision = preConfigDecision(
        nowEpochMs = nowEpochMs,
        desiredConnected = desiredConnected,
        pauseUntilEpochMs = pauseUntilEpochMs,
        tunnelActive = tunnelActive,
        nextRestoreAtEpochMs = nextRestoreAtEpochMs,
        sessionWasConnected = sessionWasConnected,
    ) ?: if (hasStartConfig) Decision.Start else Decision.SkipNoConfig

    fun retryDelayMs(attempt: Int, nightMode: Boolean): Long {
        val first = if (nightMode) NightFirstRetryMs else FirstRetryMs
        val shift = (attempt - 1).coerceIn(0, 5)
        return (first shl shift).coerceAtMost(MaxRetryMs)
    }

    private const val FirstRetryMs = 60_000L
    private const val NightFirstRetryMs = 5 * 60_000L
    private const val MaxRetryMs = 30 * 60_000L
    internal const val NoConfigRetryMs = 30 * 60_000L
}
