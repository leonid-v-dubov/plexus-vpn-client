package ing.plexus.vpn.vpn

/** Power budget for foreground-notification statistics refreshes. State
 * transitions still wake the loop immediately through its conflated refresh
 * signal; these intervals only pace cosmetic uptime/rate counter repaints.
 * The screen-off budget is deliberately coarse because a persistent VPN
 * notification must not keep feeding NotificationManager while nobody can
 * act on its live counters. */
object VpnNotificationUpdatePolicy {
    const val InteractiveUpdateMs = 5_000L
    const val BackgroundUpdateMs = 5 * 60_000L

    fun updateDelayMs(screenInteractive: Boolean): Long =
        if (screenInteractive) InteractiveUpdateMs else BackgroundUpdateMs
}
