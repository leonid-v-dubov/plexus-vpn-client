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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

enum class UpdateNotifyOutcome(val wireValue: String) {
    Notified("notified"),
    AlreadyNotified("already-notified"),
    NoUpdate("no-update"),
    RateLimited("rate-limited"),
    Failed("failed"),
    Timeout("timeout"),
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
        data object OverallTimeout : FetchOutcome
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
        val overallDeadlineMs = startedAtMs + UpdateCheckOverallTimeoutMs
        val outcome = withTimeoutOrNull(UpdateCheckOverallTimeoutMs) {
            try {
                FetchOutcome.Success(
                    controller.checkForUpdate(
                        currentVersionCode = currentVersionCode,
                        supportedAbis = supportedAbis,
                        diagnosticLog = diagnosticLog,
                        source = UpdateCheckSource.ServiceLoop,
                        throwIfCancelled = { coroutineContext.ensureActive() },
                        overallDeadlineMs = overallDeadlineMs,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (timeout: UpdateOverallTimeoutException) {
                FetchOutcome.OverallTimeout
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
            FetchOutcome.OverallTimeout -> {
                controller.noteUpdateCheckAttempt(System.currentTimeMillis(), false)
                diagnosticLog.basic(
                    "update.check.timeout",
                    "source" to UpdateCheckSource.ServiceLoop.wireValue,
                    "timeoutMs" to UpdateCheckOverallTimeoutMs,
                    "durationMs" to (System.currentTimeMillis() - startedAtMs),
                )
                UpdateNotifyOutcome.Timeout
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

    /** Handles the server-wide release topic. The push is only a wake-up hint: it posts the
     * normal local update notification and never downloads or installs anything by itself. */
    fun notifyReleasePushHint(version: String, versionCode: Int, currentVersionCode: Int) {
        if (!version.matches(VersionPattern)) return
        if (versionCode <= currentVersionCode) return
        val notifiedVersionCode = preferences.getInt(KeyNotifiedVersionCode, 0)
        if (versionCode <= notifiedVersionCode) return
        if (postNotification(version).posted) {
            preferences.edit().putInt(KeyNotifiedVersionCode, versionCode).commit()
        }
    }

    private fun postNotification(version: String): NotificationPostResult {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return NotificationPostResult(posted = false, notificationsEnabled = false)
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
        private const val ChannelId = "app-updates"
        private const val UpdateCheckOverallTimeoutMs = 40_000L
        private val NotificationLock = Any()
        private val VersionPattern = Regex("[0-9A-Za-z.+-]{1,40}")
    }
}
