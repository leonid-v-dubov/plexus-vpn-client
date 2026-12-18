package ing.plexus.vpn.update

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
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
 * clean up partial chunks deterministically. The foreground notification keeps
 * the process alive after the user leaves the activity, while the bounded
 * partial wake lock keeps the CPU running for this user-initiated transfer
 * after the screen turns off. */
class AppUpdateDownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: AppUpdateController
    private lateinit var diagnosticLog: DiagnosticLog
    private var downloadJob: Job? = null
    private var notificationJob: Job? = null
    private var activeDownloadToken: String? = null
    private var pendingRestartToken: String? = null
    private var downloadWakeLock: PowerManager.WakeLock? = null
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
        releaseDownloadWakeLock()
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
        acquireDownloadWakeLock()
        val startedAtElapsedMs = SystemClock.elapsedRealtime()
        val resumedBytes = controller.queryDownload(stored).downloadedBytes
        diagnosticLog.basic(
            "update.download.start",
            "version" to stored.version,
            "preferredArtifactHost" to artifactHostLabel(stored.downloadBaseUrl),
            "sizeBytes" to stored.sizeBytes,
            "chunks" to UpdateDownloadChunks.ranges(stored.sizeBytes).size,
            "resumeBytes" to resumedBytes,
        )
        notificationJob = serviceScope.launch {
            while (isActive) {
                delay(ProgressNotificationIntervalMs)
                postProgress(stored)
            }
        }
        downloadJob = serviceScope.launch {
            try {
                val downloadReport = withContext(Dispatchers.IO) {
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
                val transferredBytes = (artifact.length() - resumedBytes).coerceAtLeast(0L)
                val apiChunks = downloadReport.chunks.count { chunk ->
                    chunk.url?.let(::artifactHostLabel) == ApiArtifactHost
                }
                val ruChunks = downloadReport.chunks.count { chunk ->
                    chunk.url?.let(::artifactHostLabel) == RuArtifactHost
                }
                val finishFields = mutableListOf<Pair<String, Any?>>(
                    "outcome" to "success",
                    "preferredArtifactHost" to artifactHostLabel(stored.downloadBaseUrl),
                    "apiFetchedChunks" to apiChunks,
                    "ruFetchedChunks" to ruChunks,
                    "maxChunkAttempts" to downloadReport.chunks.maxOf { it.attempts },
                    "sizeBytes" to artifact.length(),
                    "transferredBytes" to transferredBytes,
                    "durationMs" to durationMs,
                )
                if (transferredBytes > 0L) {
                    finishFields += "averageKbps" to (transferredBytes * 8L / durationMs)
                }
                diagnosticLog.basic("update.download.finish", *finishFields.toTypedArray())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                controller.noteDownloadFailed(failure, downloadToken = stored.downloadToken)
                val durationMs = (SystemClock.elapsedRealtime() - startedAtElapsedMs).coerceAtLeast(1L)
                diagnosticLog.basic(
                    "update.download.finish",
                    "outcome" to "failure",
                    "preferredArtifactHost" to artifactHostLabel(stored.downloadBaseUrl),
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
                releaseDownloadWakeLock()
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

    private fun acquireDownloadWakeLock() {
        if (downloadWakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        downloadWakeLock = runCatching {
            powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                WakeLockTag,
            ).apply {
                setReferenceCounted(false)
                acquire(WakeLockTimeoutMs)
            }
        }.getOrNull()
    }

    private fun releaseDownloadWakeLock() {
        runCatching {
            downloadWakeLock?.takeIf { it.isHeld }?.release()
        }
        downloadWakeLock = null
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
        private const val WakeLockTimeoutMs = 30L * 60 * 1000
        private const val WakeLockTag = "plexus:update-download"
        private const val ApiArtifactHost = "api.plexus.ing"
        private const val RuArtifactHost = "ru.api.plexus.ing"
        private val TerminalStates = setOf(
            AppUpdateController.DownloadStatus.Successful,
            AppUpdateController.DownloadStatus.Failed,
            AppUpdateController.DownloadStatus.Missing,
        )
    }
}
