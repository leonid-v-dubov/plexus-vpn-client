package ing.plexus.vpn.vpn

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.Process
import ing.plexus.vpn.core.control.NightSaverSchedule
import ing.plexus.vpn.settings.NightSaverPackagePolicy
import ing.plexus.vpn.settings.VpnSettingsStore
import java.util.Calendar

/** Android runtime view of the night saver. It activates only inside the
 * configured local-time window while the device is not in interactive use:
 * either the screen is off or the keyguard is still locked. The restriction is
 * deliberately enforced in xray owner routing rather than by Android app
 * exclusion — exclusion would bypass the tunnel, not stop the traffic. */
class NightSaverController(
    private val context: Context,
    private val settingsStore: VpnSettingsStore,
    private val minuteOfDayProvider: () -> Int = {
        val now = Calendar.getInstance()
        now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    },
) {
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)

    fun activeNow(): Boolean {
        if (!settingsStore.nightSaverEnabled()) return false
        if (!NightSaverSchedule.isActive(
                settingsStore.nightSaverStartMinute(),
                settingsStore.nightSaverEndMinute(),
                minuteOfDayProvider(),
            )
        ) {
            return false
        }
        val interactive = powerManager?.isInteractive == true
        val locked = keyguardManager?.isKeyguardLocked == true
        return locked || !interactive
    }

    /** Milliseconds until the configured window itself changes state. The
     * monitor loop uses this only as a reevaluation deadline; screen and
     * keyguard transitions still arrive through their broadcasts. */
    fun millisUntilScheduleBoundary(): Long? {
        if (!settingsStore.nightSaverEnabled()) return null
        val minutes = NightSaverSchedule.minutesUntilBoundary(
            settingsStore.nightSaverStartMinute(),
            settingsStore.nightSaverEndMinute(),
            minuteOfDayProvider(),
        ) ?: return null
        val now = Calendar.getInstance()
        val elapsedInMinuteMs = now.get(Calendar.SECOND) * 1000L + now.get(Calendar.MILLISECOND)
        return (minutes * 60_000L - elapsedInMinuteMs).coerceAtLeast(500L)
    }

    /** UIDs whose tunnel packets are blackholed while the restriction is active.
     * System UIDs stay untouched: blocking Android connectivity, netd or radio
     * services would cost more power through recovery churn than it saves. If
     * several packages share a UID and any of them is allowed, the whole UID
     * stays allowed because Android routing cannot split it.
     *
     * The blocked inventory deliberately matches the launcher-entry inventory
     * exposed in settings. Broad installed-package visibility would require the
     * Play-restricted QUERY_ALL_PACKAGES permission, while components without a
     * launcher entry cannot be presented or overridden in the picker anyway. */
    fun blockedProcessUids(): Set<Int> {
        if (!settingsStore.nightSaverTrafficLimitEnabled()) return emptySet()
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = runCatching {
            context.packageManager.queryIntentActivities(launchIntent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo }
        }.getOrDefault(emptyList())
        val allowedPackages = settingsStore.nightSaverAllowedApps() +
            NightSaverPackagePolicy.PushInfrastructurePackages +
            context.packageName
        val packagesByUid = mutableMapOf<Int, MutableSet<String>>()
        installed.forEach { app ->
            if (app.uid >= Process.FIRST_APPLICATION_UID) {
                packagesByUid.getOrPut(app.uid) { mutableSetOf() }.add(app.packageName)
            }
        }
        return packagesByUid.entries
            .filter { (_, packages) -> packages.none { it in allowedPackages } }
            .map { it.key }
            .toSet()
    }
}
