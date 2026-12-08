package ing.plexus.vpn.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import ing.plexus.vpn.R

/** The in-app update card only reaches users who actually open the app. A
 * background check that discovers an update therefore also posts exactly one
 * system notification per version; tapping it opens the app where the card
 * drives the download. Rate limiting is shared with the in-app check through
 * the controller, so the notification path never doubles network fetches.
 * Only the full flavor constructs this — store distribution owns updates in
 * the play flavor. */
class AppUpdateNotifier(private val context: Context) {

    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    /** Blocking; invoke on an IO dispatcher. Silently returns on any failure —
     * update notification is best-effort and must never surface errors in a
     * background context. */
    fun checkAndNotify(controller: AppUpdateController, currentVersionCode: Int, supportedAbis: List<String>) {
        if (!controller.updateCheckDue(System.currentTimeMillis())) return
        val outcome = runCatching { controller.checkForUpdate(currentVersionCode, supportedAbis) }
        controller.noteUpdateCheckAttempt(System.currentTimeMillis(), outcome.isSuccess)
        val update = outcome.getOrNull() ?: return
        if (update.versionCode <= preferences.getInt(KeyNotifiedVersionCode, 0)) return
        postNotification(update.version)
        preferences.edit().putInt(KeyNotifiedVersionCode, update.versionCode).apply()
    }

    private fun postNotification(version: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ChannelId,
                    context.getString(R.string.update_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ChannelId)
        } else {
            Notification.Builder(context)
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = builder
            .setContentTitle(context.getString(R.string.update_notification_title, version))
            .setContentText(context.getString(R.string.update_notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setAutoCancel(true)
            .apply { contentIntent?.let { setContentIntent(it) } }
            .build()
        runCatching { manager.notify(NotificationId, notification) }
    }

    companion object {
        private const val PreferencesName = "app_update"
        private const val KeyNotifiedVersionCode = "notified_version_code"
        private const val NotificationId = 43
        private const val ChannelId = "app-updates"
    }
}
