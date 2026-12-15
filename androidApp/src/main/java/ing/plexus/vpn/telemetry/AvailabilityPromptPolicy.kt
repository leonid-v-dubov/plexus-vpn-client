package ing.plexus.vpn.telemetry

/** Pure decision logic for the one-time availability-reporting opt-in prompt.
 *
 *  The owner-approved contract:
 *  - the prompt may appear starting from the second cold app launch;
 *  - it is never shown while reporting is already enabled or once the user has
 *    made an explicit choice (the toggle in settings or the dialog's own
 *    buttons both count as a choice);
 *  - after the first decline it may repeat exactly once, no sooner than
 *    [RepeatIntervalMs] later, and never again after the second show.
 *
 *  Keeping this pure lets unit tests pin the cadence without Android prefs. */
object AvailabilityPromptPolicy {

    const val RepeatIntervalMs: Long = 30L * 24L * 60L * 60L * 1000L
    const val MaxShows: Int = 2
    const val MinLaunchCount: Int = 2

    fun shouldShow(
        reportingEnabled: Boolean,
        userInteracted: Boolean,
        launchCount: Int,
        shownCount: Int,
        lastShownAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (reportingEnabled || userInteracted) return false
        if (launchCount < MinLaunchCount) return false
        if (shownCount >= MaxShows) return false
        if (shownCount == 1 && nowMs - lastShownAtMs < RepeatIntervalMs) return false
        return true
    }
}
