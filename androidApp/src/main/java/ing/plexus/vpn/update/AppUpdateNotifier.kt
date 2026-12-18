package ing.plexus.vpn.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import ing.plexus.vpn.R
import ing.plexus.vpn.diagnostics.DiagnosticLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

enum class UpdateNotifyOutcome(val wireValue: String) {
    Notified("notified"),
    AlreadyNotified("already-notified"),
    NoUpdate("no-update"),
    RateLimited("rate-limited"),
    Failed("failed"),
    Timeout("timeout"),
}

internal const val AppUpdateNotificationChannelId = "app-updates"

internal fun ensureAppUpdateNotificationChannel(context: Context): NotificationManager? {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        manager.createNotificationChannel(
            NotificationChannel(
                AppUpdateNotificationChannelId,
                context.getString(R.string.update_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }
    return manager
}

/** The in-app update card only reaches users who actually open the app. Any
 * discovered update is therefore persisted by the controller, and the service
 * loop posts exactly one system notification per version without needing a
 * fresh network fetch. Tapping it opens the app where the card drives the
 * download. Rate limiting is shared with the in-app check through the
 * controller, so the notification path never doubles network fetches. Only
 * the full flavor constructs this — store distribution owns updates in the
 * play flavor. */
class AppUpdateNotifier(private val context: Context) {

    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    private enum class DiscoveredNotificationResult {
        Posted,
        AlreadyNotified,
        NoUpdate,
        PostFailed,
    }

    private sealed interface FetchOutcome {
        data class Success(val update: AppUpdateController.Update?) : FetchOutcome
        data class Failure(val error: Exception) : FetchOutcome
    }

    private data class NotificationPostResult(
        val posted: Boolean,
        val notificationsEnabled: Boolean,
        val error: Exception? = null,
    )

    suspend fun checkAndNotify(
        controller: AppUpdateController,
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog,
    ): UpdateNotifyOutcome {
        when (notifyDiscovered(controller, currentVersionCode, supportedAbis, diagnosticLog)) {
            DiscoveredNotificationResult.Posted -> return UpdateNotifyOutcome.Notified
            DiscoveredNotificationResult.PostFailed -> return UpdateNotifyOutcome.Failed
            else -> Unit
        }
        val due = controller.updateCheckDue(System.currentTimeMillis())
        diagnosticLog.verbose(
            "update.check.rate-limit",
            "source" to UpdateCheckSource.ServiceLoop.wireValue,
            "due" to due,
        )
        if (!due) return UpdateNotifyOutcome.RateLimited
        diagnosticLog.basic(
            "update.check.start",
            "source" to UpdateCheckSource.ServiceLoop.wireValue,
            "currentVersionCode" to currentVersionCode,
        )
        val startedAtMs = System.currentTimeMillis()
        // The outer timeout is now a genuine bound: the controller's fetches
        // ride cancellable OkHttp calls, so abandoning the coroutine here
        // actually aborts the in-flight socket work instead of leaving an
        // orphaned blocking thread running for minutes.
        val outcome = withTimeoutOrNull(UpdateCheckOverallTimeoutMs) {
            try {
                FetchOutcome.Success(
                    controller.checkForUpdate(
                        currentVersionCode = currentVersionCode,
                        supportedAbis = supportedAbis,
                        diagnosticLog = diagnosticLog,
                        source = UpdateCheckSource.ServiceLoop,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                FetchOutcome.Failure(failure)
            }
        }
        return when (outcome) {
            null -> {
                controller.noteUpdateCheckAttempt(System.currentTimeMillis(), false)
                diagnosticLog.basic(
                    "update.check.timeout",
                    "source" to UpdateCheckSource.ServiceLoop.wireValue,
                    "timeoutMs" to UpdateCheckOverallTimeoutMs,
                    "durationMs" to (System.currentTimeMillis() - startedAtMs),
                )
                UpdateNotifyOutcome.Timeout
            }
            is FetchOutcome.Failure -> {
                controller.noteUpdateCheckAttempt(System.currentTimeMillis(), false)
                diagnosticLog.basic(
                    "update.check.failure",
                    "source" to UpdateCheckSource.ServiceLoop.wireValue,
                    "error" to outcome.error,
                    "durationMs" to (System.currentTimeMillis() - startedAtMs),
                )
                UpdateNotifyOutcome.Failed
            }
            is FetchOutcome.Success -> {
                controller.noteUpdateCheckAttempt(System.currentTimeMillis(), true)
                val update = outcome.update
                if (update == null) {
                    diagnosticLog.basic(
                        "update.check.finish",
                        "source" to UpdateCheckSource.ServiceLoop.wireValue,
                        "outcome" to UpdateNotifyOutcome.NoUpdate.wireValue,
                        "durationMs" to (System.currentTimeMillis() - startedAtMs),
                    )
                    UpdateNotifyOutcome.NoUpdate
                } else {
                    when (notifyDiscovered(controller, currentVersionCode, supportedAbis, diagnosticLog)) {
                        DiscoveredNotificationResult.Posted -> UpdateNotifyOutcome.Notified
                        DiscoveredNotificationResult.AlreadyNotified -> UpdateNotifyOutcome.AlreadyNotified
                        DiscoveredNotificationResult.PostFailed -> UpdateNotifyOutcome.Failed
                        DiscoveredNotificationResult.NoUpdate -> UpdateNotifyOutcome.NoUpdate
                    }
                }
            }
        }
    }

    fun hasUnnotifiedDiscoveredUpdate(
        controller: AppUpdateController,
        currentVersionCode: Int,
        supportedAbis: List<String>,
    ): Boolean = synchronized(NotificationLock) {
        val update = controller.discoveredUpdate(currentVersionCode, supportedAbis) ?: return@synchronized false
        update.versionCode > preferences.getInt(KeyNotifiedVersionCode, 0)
    }

    private fun notifyDiscovered(
        controller: AppUpdateController,
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog,
    ): DiscoveredNotificationResult = synchronized(NotificationLock) {
        val update = controller.discoveredUpdate(currentVersionCode, supportedAbis)
            ?: return@synchronized DiscoveredNotificationResult.NoUpdate
        val notifiedVersionCode = preferences.getInt(KeyNotifiedVersionCode, 0)
        if (update.versionCode <= notifiedVersionCode) {
            diagnosticLog.verbose(
                "update.notify.skipped",
                "reason" to "already-notified",
                "versionCode" to update.versionCode,
                "notifiedVersionCode" to notifiedVersionCode,
            )
            return@synchronized DiscoveredNotificationResult.AlreadyNotified
        }
        val result = postNotification(update.version)
        if (!result.posted) {
            diagnosticLog.basic(
                "update.notify.failed",
                "version" to update.version,
                "versionCode" to update.versionCode,
                "notificationsEnabled" to result.notificationsEnabled,
                "error" to (result.error ?: Exception("notification manager unavailable")),
            )
            return@synchronized DiscoveredNotificationResult.PostFailed
        }
        preferences.edit().putInt(KeyNotifiedVersionCode, update.versionCode).commit()
        diagnosticLog.basic(
            "update.notify.posted",
            "version" to update.version,
            "versionCode" to update.versionCode,
            "notifiedVersionCode" to update.versionCode,
            "notificationsEnabled" to result.notificationsEnabled,
        )
        DiscoveredNotificationResult.Posted
    }

    private fun postNotification(version: String): NotificationPostResult {
        val manager = ensureAppUpdateNotificationChannel(context)
            ?: return NotificationPostResult(posted = false, notificationsEnabled = false)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, AppUpdateNotificationChannelId)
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
        val notificationsEnabled = manager.areNotificationsEnabled()
        return try {
            manager.notify(NotificationId, notification)
            NotificationPostResult(posted = true, notificationsEnabled = notificationsEnabled)
        } catch (failure: Exception) {
            NotificationPostResult(posted = false, notificationsEnabled = notificationsEnabled, error = failure)
        }
    }

    companion object {
        private const val PreferencesName = "app_update"
        private const val KeyNotifiedVersionCode = "notified_version_code"
        private const val NotificationId = 43
        private const val UpdateCheckOverallTimeoutMs = 40_000L
        private val NotificationLock = Any()
        private val VersionPattern = Regex("[0-9A-Za-z.+-]{1,40}")
    }
}
