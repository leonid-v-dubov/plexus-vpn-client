package ing.plexus.vpn.reliability

/** Pure visibility policy for the always-on enrollment hint on the connect
 * screen. The hint exists because OEM process death leaves the tunnel down
 * until the next scheduler wakeup, while the platform always-on mode makes the
 * system itself restart the service — but it must not nag: two dismissals retire
 * it permanently, the first one only for a cooldown, and uncertainty (no live
 * service observation yet) never prompts. */
internal object AlwaysOnHintPlanner {
    internal const val MaxDismissals = 2
    internal const val DismissCooldownMs = 7 * 24 * 3_600_000L

    fun shouldShow(
        alwaysOnEnabled: Boolean?,
        sessionWasConnected: Boolean,
        dismissCount: Int,
        lastDismissAtEpochMs: Long,
        nowEpochMs: Long,
    ): Boolean {
        if (alwaysOnEnabled != false) return false
        if (!sessionWasConnected) return false
        if (dismissCount >= MaxDismissals) return false
        if (dismissCount > 0 && nowEpochMs - lastDismissAtEpochMs < DismissCooldownMs) return false
        return true
    }
}
