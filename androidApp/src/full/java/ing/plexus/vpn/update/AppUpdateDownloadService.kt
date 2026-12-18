package ing.plexus.vpn.update

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import ing.plexus.vpn.R
import ing.plexus.vpn.diagnostics.DiagnosticLog
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Foreground transport for user-initiated APK downloads. Keeping the transfer
 * inside the app process preserves bounded parallel ranges and lets cancellation
 * clean up partial chunks deterministically; the foreground notification keeps
 * large universal downloads alive after the user leaves the activity. */
class AppUpdateDownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: AppUpdateController
    private lateinit var diagnosticLog: DiagnosticLog
    private var downloadJob: Job? = null
    private var notificationJob: Job? = null
    private var activeDownloadToken: String? = null
    private var pendingRestartToken: String? = null
    private var cancelRequested = false

    override fun onCreate() {
        super.onCreate()
        controller = AppUpdateController(this)
        diagnosticLog = DiagnosticLog(this)
        ensureAppUpdateNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            AppUpdateDownloadServiceLauncher.ActionCancel -> cancelActiveDownload(
                intent.getStringExtra(AppUpdateDownloadServiceLauncher.ExtraDownloadToken),
            )
            else -> startDownloadIfNeeded(
                intent?.getStringExtra(AppUpdateDownloadServiceLauncher.ExtraDownloadToken),
            )
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        notificationJob?.cancel()
        if (!cancelRequested) downloadJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startDownloadIfNeeded(requestedToken: String? = null) {
        if (downloadJob?.isActive == true) {
            if (requestedToken != null && requestedToken != activeDownloadToken) {
                pendingRestartToken = requestedToken
            }
            return
        }
        startForegroundWithType(buildInitialNotification())
        val stored = controller.storedDownload()
        if (stored == null || stored.state in TerminalStates) {
            finishService()
            return
        }
        if (requestedToken != null && requestedToken != stored.downloadToken) {
            finishService()
            return
        }
        cancelRequested = false
        activeDownloadToken = stored.downloadToken
        if (controller.targetFile(stored.fileName)?.length() == stored.sizeBytes) {
            controller.noteDownloadSucceeded(stored.downloadToken)
            finishService()
            return
        }
        startForegroundWithType(buildProgressNotification(stored, 0L))
        controller.noteDownloadStarted(stored.downloadToken)
        val startedAtElapsedMs = SystemClock.elapsedRealtime()
        diagnosticLog.basic(
            "update.download.start",
            "version" to stored.version,
            "artifactHost" to artifactHostLabel(stored.downloadBaseUrl),
            "sizeBytes" to stored.sizeBytes,
            "chunks" to UpdateDownloadChunks.ranges(stored.sizeBytes).size,
        )
        notificationJob = serviceScope.launch {
            while (isActive) {
                delay(ProgressNotificationIntervalMs)
                postProgress(stored)
            }
        }
        downloadJob = serviceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ParallelArtifactDownloader().download(
                        urls = controller.artifactDownloadUrls(stored),
                        sizeBytes = stored.sizeBytes,
                    ) { index ->
                        controller.chunkFile(stored.fileName, index)
                            ?: throw IOException("update chunk storage unavailable")
                    }
                }
                val artifact = withContext(Dispatchers.IO) { controller.assembleDownload(stored) }
                    ?: throw IOException("update artifact assembly failed")
                controller.noteDownloadSucceeded(stored.downloadToken)
                val durationMs = (SystemClock.elapsedRealtime() - startedAtElapsedMs).coerceAtLeast(1L)
                diagnosticLog.basic(
                    "update.download.finish",
                    "outcome" to "success",
                    "artifactHost" to artifactHostLabel(stored.downloadBaseUrl),
                    "sizeBytes" to artifact.length(),
                    "durationMs" to durationMs,
                    "averageKbps" to (artifact.length() * 8L / durationMs),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                controller.noteDownloadFailed(failure, downloadToken = stored.downloadToken)
                val durationMs = (SystemClock.elapsedRealtime() - startedAtElapsedMs).coerceAtLeast(1L)
                diagnosticLog.basic(
                    "update.download.finish",
                    "outcome" to "failure",
                    "artifactHost" to artifactHostLabel(stored.downloadBaseUrl),
                    "error" to failure,
                    "durationMs" to durationMs,
                )
            } finally {
                notificationJob?.cancel()
                val finishedToken = stored.downloadToken
                if (cancelRequested) {
                    controller.clearStoredDownloadIfCurrent(finishedToken)
                    diagnosticLog.basic("update.download.cancelled")
                }
                cancelRequested = false
                activeDownloadToken = null
                downloadJob = null
                val restartToken = pendingRestartToken
                pendingRestartToken = null
                if (restartToken != null && restartToken != finishedToken) {
                    startDownloadIfNeeded(restartToken)
                } else {
                    finishService()
                }
            }
        }
    }

    private fun cancelActiveDownload(requestedToken: String?) {
        val active = downloadJob
        if (active?.isActive == true) {
            if (requestedToken != null && requestedToken != activeDownloadToken) return
            cancelRequested = true
            notificationJob?.cancel()
            active.cancel()
        } else {
            val stored = controller.storedDownload()
            if (requestedToken == null || requestedToken == stored?.downloadToken) {
                controller.clearStoredDownload()
                diagnosticLog.basic("update.download.cancelled")
            }
            finishService()
        }
    }

    private fun postProgress(stored: AppUpdateController.StoredDownload) {
        val snapshot = controller.queryDownload(stored)
        val manager = ensureAppUpdateNotificationChannel(this) ?: return
        manager.notify(DownloadNotificationId, buildProgressNotification(stored, snapshot.downloadedBytes))
    }

    private fun buildInitialNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, AppUpdateNotificationChannelId)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.update_download_notification_title_generic))
            .setContentText(getString(R.string.update_download_notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()
    }

    private fun buildProgressNotification(
        stored: AppUpdateController.StoredDownload,
        downloadedBytes: Long,
    ): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, AppUpdateNotificationChannelId)
        } else {
            Notification.Builder(this)
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val progressUnits = if (stored.sizeBytes > 0L) {
            ((downloadedBytes * ProgressUnits) / stored.sizeBytes).toInt().coerceIn(0, ProgressUnits)
        } else {
            0
        }
        return builder
            .setContentTitle(getString(R.string.update_download_notification_title, stored.version))
            .setContentText(getString(R.string.update_download_notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(ProgressUnits, progressUnits, stored.sizeBytes <= 0L)
            .apply { contentIntent?.let { setContentIntent(it) } }
            .build()
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                DownloadNotificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(DownloadNotificationId, notification)
        }
    }

    private fun finishService() {
        notificationJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun artifactHostLabel(downloadBaseUrl: String): String =
        downloadBaseUrl.removePrefix("https://").substringBefore('/')

    companion object {
        private const val DownloadNotificationId = 44
        private const val ProgressNotificationIntervalMs = 1_000L
        private const val ProgressUnits = 1_000
        private val TerminalStates = setOf(
            AppUpdateController.DownloadStatus.Successful,
            AppUpdateController.DownloadStatus.Failed,
            AppUpdateController.DownloadStatus.Missing,
        )
    }
}
