package ing.plexus.vpn.reliability

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import ing.plexus.vpn.R
import ing.plexus.vpn.diagnostics.DiagnosticLog

/** Quiet user-visible recovery transparency. The entire point of the idle
 * starvation incident was a long silent unprotected window; this notification
 * cannot prevent the outage but turns it into a known one afterwards. It is
 * deliberately rare — process-death episodes only, long outages only, one
 * low-importance channel the user can silence in system settings. */
class RestorationNotifier(private val context: Context) {

    fun notifyRestored(durationMs: Long) {
        val manager = ensureChannel() ?: return
        val minutes = (durationMs / 60_000L).coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val downtime = context.resources.getQuantityString(R.plurals.restoration_downtime_minutes, minutes, minutes)
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ChannelId)
        } else {
            Notification.Builder(context)
        }
        val notification = builder
            .setContentTitle(context.getString(R.string.restoration_notification_title))
            .setContentText(context.getString(R.string.restoration_notification_text, downtime))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setAutoCancel(true)
            .apply { contentIntent?.let { setContentIntent(it) } }
            .build()
        val posted = runCatching { manager.notify(NotificationId, notification) }.isSuccess
        DiagnosticLog(context).basic(
            "reliability.restoration.notified",
            "minutes" to minutes,
            "posted" to posted,
            "notificationsEnabled" to manager.areNotificationsEnabled(),
        )
    }

    private fun ensureChannel(): NotificationManager? {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ChannelId,
                    context.getString(R.string.restoration_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        return manager
    }

    private companion object {
        const val ChannelId = "restoration"
        const val NotificationId = 731003
    }
}

/** Pure decision shared by the controller: only process-death episodes are
 * worth surfacing (network-level reconnects are routine and short), and only
 * past the threshold where a user plausibly wants to know. */
internal object RestorationNotifyPolicy {
    internal const val MinDurationMs = 5 * 60_000L

    fun shouldNotify(durationMs: Long, evidence: String): Boolean =
        evidence == VpnRestorationTracker.EvidenceProcessDeath && durationMs >= MinDurationMs
}
