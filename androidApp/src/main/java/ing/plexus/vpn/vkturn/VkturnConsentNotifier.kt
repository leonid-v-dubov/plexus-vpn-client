package ing.plexus.vpn.vkturn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import ing.plexus.vpn.R

/** System-level surfacing of the reserve-channel consent decision. When every
 * regular transport has failed and the unconsented vkturn fallback is the only
 * untried path, the tunnel service posts one high-priority notification: the
 * user is otherwise offline with no explanation. Tapping it opens the app
 * straight into the risk-consent dialog. The notification never carries
 * transport, server or subscription details — the decision context lives in
 * the app. Mirrors the update notifier's single-instance semantics: a fixed
 * notification id means re-posts update in place instead of stacking. */
class VkturnConsentNotifier(private val context: Context) {

    fun postConsentNeeded() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ChannelId,
                    context.getString(R.string.vkturn_consent_notification_channel_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ChannelId)
        } else {
            Notification.Builder(context)
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.putExtra(ExtraVkturnConsentRequest, true)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = builder
            .setContentTitle(context.getString(R.string.vkturn_consent_notification_title))
            .setContentText(context.getString(R.string.vkturn_consent_notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            // the reliability retry loop re-posts on every failed run — the
            // first alert is the signal, repeats update silently in place
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .apply { contentIntent?.let { setContentIntent(it) } }
            .build()
        runCatching { manager.notify(NotificationId, notification) }
    }

    fun cancel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(NotificationId) }
    }

    companion object {
        /** Boolean extra on the launch intent: open straight into the vkturn
         *  risk-consent dialog. */
        const val ExtraVkturnConsentRequest = "ing.plexus.vpn.extra.VKTURN_CONSENT_REQUEST"
        private const val NotificationId = 44
        private const val ChannelId = "vpn-fallback-alerts"
    }
}
