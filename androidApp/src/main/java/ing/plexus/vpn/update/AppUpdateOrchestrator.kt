package ing.plexus.vpn.update

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.control.ProgressStallDetector
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.ui.AppUpdateStage
import ing.plexus.vpn.ui.AppUpdateUiState
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.vpn.TunnelStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the whole in-app update state machine: periodic and manual update
 *  checks, download-service orchestration, stall detection, verification,
 *  cancellation and the install hand-off. The activity keeps only the UI
 *  shell (dialog rendering, the install-permission activity-result launcher)
 *  and supplies platform capabilities as lambdas, so the orchestration logic
 *  is testable without an activity lifecycle. */
class AppUpdateOrchestrator(
    private val scope: CoroutineScope,
    private val applicationContext: Context,
    private val updateController: AppUpdateController,
    private val diagnosticLog: DiagnosticLog,
    private val appUpdatesEnabled: Boolean,
    private val versionCode: Int,
    private val supportedAbis: List<String>,
    private val fallbackTunnelPhase: () -> ConnectionPhase?,
    private val toast: (Int) -> Unit,
    private val toastCheckStartedRes: Int,
    private val toastCheckFailedRes: Int,
    private val toastNoUpdateRes: Int,
    private val progressText: (downloadedBytes: Long, totalBytes: Long?) -> String,
    private val onNotifyUpdateAvailable: () -> Unit,
    private val launchInstallPermissionSettings: () -> Unit,
    private val startInstaller: (Intent) -> Boolean,
) {

    var state by mutableStateOf<AppUpdateUiState?>(null)
        private set

    private var currentUpdate: AppUpdateController.Update? = null
    private var checkJob: kotlinx.coroutines.Job? = null
    private var pollJob: kotlinx.coroutines.Job? = null

    fun initialize() {
        scope.launch {
            val stored = withContext(Dispatchers.IO) { updateController.storedDownload() }
            if (stored != null && stored.versionCode > versionCode) {
                currentUpdate = updateFromStored(stored)
                ensureUpdateDownloadService(stored)
                observeStoredUpdate(stored)
            } else {
                if (stored != null) {
                    withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
                }
                check()
            }
        }
    }

    fun checkManually() {
        if (!appUpdatesEnabled) return
        if (checkJob?.isActive == true) {
            toast(toastCheckStartedRes)
            return
        }
        check(force = true, notifyUser = true)
    }

    fun check(force: Boolean = false, notifyUser: Boolean = false) {
        if (!appUpdatesEnabled || checkJob?.isActive == true) return
        updateController.discoveredUpdate(versionCode, supportedAbis)?.let(::presentAvailable)
        val due = updateController.updateCheckDue(System.currentTimeMillis())
        diagnosticLog.verbose(
            "update.check.rate-limit",
            "source" to UpdateCheckSource.InApp.wireValue,
            "due" to due,
        )
        if (!force && !due) return
        if (notifyUser) {
            toast(toastCheckStartedRes)
        }
        diagnosticLog.basic(
            "update.check.start",
            "source" to UpdateCheckSource.InApp.wireValue,
            "currentVersionCode" to versionCode,
            "manual" to force,
        )
        checkJob = scope.launch {
            val startedAtMs = System.currentTimeMillis()
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    updateController.checkForUpdate(
                        currentVersionCode = versionCode,
                        supportedAbis = supportedAbis,
                        diagnosticLog = diagnosticLog,
                        source = UpdateCheckSource.InApp,
                    )
                }
            }
            updateController.noteUpdateCheckAttempt(System.currentTimeMillis(), outcome.isSuccess)
            val update = outcome.getOrNull()
            val failure = outcome.exceptionOrNull()
            when {
                failure != null -> {
                    diagnosticLog.basic(
                        "update.check.failure",
                        "source" to UpdateCheckSource.InApp.wireValue,
                        "error" to failure,
                        "durationMs" to (System.currentTimeMillis() - startedAtMs),
                    )
                    if (notifyUser) toast(toastCheckFailedRes)
                }
                update != null -> {
                    presentAvailable(update)
                    if (notifyUser) onNotifyUpdateAvailable()
                }
                else -> {
                    diagnosticLog.basic(
                        "update.check.finish",
                        "source" to UpdateCheckSource.InApp.wireValue,
                        "outcome" to "no-update",
                        "durationMs" to (System.currentTimeMillis() - startedAtMs),
                    )
                    if (notifyUser) toast(toastNoUpdateRes)
                }
            }
        }
    }

    fun resumeObservation() {
        if (!appUpdatesEnabled || pollJob?.isActive == true) return
        scope.launch {
            val stored = withContext(Dispatchers.IO) { updateController.storedDownload() }
            if (stored != null && stored.versionCode > versionCode) {
                if (currentUpdate == null) currentUpdate = updateFromStored(stored)
                ensureUpdateDownloadService(stored)
                observeStoredUpdate(stored)
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /** Direct install retry for the permission-round-trip callback: the
     *  activity-result launcher must reach the install flow even when the
     *  compose state has not been restored yet after a recreation, so this
     *  deliberately bypasses the UI-state machine exactly like the pre-
     *  extraction activity code did. */
    fun retryInstall() {
        install()
    }

    fun onPrimaryClick() {
        when (state?.stage) {
            AppUpdateStage.Available,
            AppUpdateStage.Failed,
            -> startDownload()
            AppUpdateStage.ReadyToInstall -> install()
            else -> Unit
        }
    }

    fun cancelDownload() {
        val current = state ?: return
        if (current.stage != AppUpdateStage.Downloading) return
        pollJob?.cancel()
        scope.launch {
            cancelAndClearUpdateDownload()
            state = current.copy(
                stage = AppUpdateStage.Available,
                downloadedBytes = 0,
                progressText = null,
            )
        }
    }

    private fun presentAvailable(update: AppUpdateController.Update) {
        when (state?.stage) {
            AppUpdateStage.Downloading,
            AppUpdateStage.Verifying,
            AppUpdateStage.ReadyToInstall,
            -> return
            else -> Unit
        }
        currentUpdate = update
        state = AppUpdateUiState(
            version = update.version,
            stage = AppUpdateStage.Available,
            totalBytes = update.artifact.sizeBytes,
        )
    }

    private fun updateFromStored(stored: AppUpdateController.StoredDownload): AppUpdateController.Update =
        AppUpdateController.Update(
            version = stored.version,
            versionCode = stored.versionCode,
            abi = stored.abi,
            artifact = AppUpdateArtifact(stored.fileName, stored.sha256, stored.sizeBytes),
            downloadBaseUrl = stored.downloadBaseUrl,
        )

    private fun ensureUpdateDownloadService(stored: AppUpdateController.StoredDownload) {
        when (stored.state) {
            AppUpdateController.DownloadStatus.Pending,
            AppUpdateController.DownloadStatus.Running,
            AppUpdateController.DownloadStatus.Paused,
            -> AppUpdateDownloadServiceLauncher.start(applicationContext, stored.downloadToken)
            else -> Unit
        }
    }

    private fun observeStoredUpdate(stored: AppUpdateController.StoredDownload) {
        pollJob?.cancel()
        pollJob = scope.launch {
            val stallDetector = ProgressStallDetector()
            while (isActive) {
                val download = withContext(Dispatchers.IO) { updateController.queryDownload(stored) }
                when (download.status) {
                    AppUpdateController.DownloadStatus.Pending,
                    AppUpdateController.DownloadStatus.Running,
                    AppUpdateController.DownloadStatus.Paused,
                    -> {
                        val total = stored.sizeBytes
                        state = AppUpdateUiState(
                            version = stored.version,
                            stage = AppUpdateStage.Downloading,
                            downloadedBytes = download.downloadedBytes,
                            totalBytes = total,
                            progressText = progressText(download.downloadedBytes, total),
                        )
                        val stallThreshold = if (download.status == AppUpdateController.DownloadStatus.Running) {
                            RunningUpdateStallThresholdMs
                        } else {
                            QueuedUpdateStallThresholdMs
                        }
                        if (stallDetector.isStalled(download.downloadedBytes, SystemClock.elapsedRealtime(), stallThreshold)) {
                            failStalledUpdateDownload(stored)
                            return@launch
                        }
                        delay(700)
                    }
                    AppUpdateController.DownloadStatus.Successful -> {
                        verifyStoredUpdate(stored)
                        return@launch
                    }
                    AppUpdateController.DownloadStatus.Failed,
                    AppUpdateController.DownloadStatus.Missing,
                    -> {
                        showUpdateFailure(stored)
                        return@launch
                    }
                }
            }
        }
    }

    private suspend fun cancelAndClearUpdateDownload() {
        val downloadToken = withContext(Dispatchers.IO) { updateController.storedDownload()?.downloadToken }
        val cancelDelivered = AppUpdateDownloadServiceLauncher.cancel(applicationContext, downloadToken)
        if (!cancelDelivered) {
            withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
            return
        }
        repeat(UpdateDownloadCancelWaitRounds) {
            val cleared = withContext(Dispatchers.IO) { updateController.storedDownload() == null }
            if (cleared) return
            delay(UpdateDownloadCancelPollMs)
        }
        withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
    }

    private suspend fun failStalledUpdateDownload(stored: AppUpdateController.StoredDownload) {
        cancelAndClearUpdateDownload()
        showUpdateFailure(stored)
    }

    private suspend fun verifyStoredUpdate(stored: AppUpdateController.StoredDownload) {
        state = AppUpdateUiState(
            version = stored.version,
            stage = AppUpdateStage.Verifying,
            totalBytes = stored.sizeBytes,
        )
        val verified = withContext(Dispatchers.IO) {
            updateController.stagedInstall() != null ||
                updateController.targetFile(stored.fileName)?.let { file ->
                    updateController.stageVerifiedDownload(file, stored.sha256, stored.sizeBytes)
                } != null
        }
        if (verified) {
            state = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
            )
        } else {
            withContext(Dispatchers.IO) {
                updateController.deleteDownloadFiles(stored)
            }
            showUpdateFailure(stored)
        }
    }

    private fun showUpdateFailure(stored: AppUpdateController.StoredDownload) {
        state = AppUpdateUiState(
            version = stored.version,
            stage = AppUpdateStage.Failed,
            totalBytes = stored.sizeBytes,
        )
    }

    private fun startDownload() {
        val update = currentUpdate ?: return
        if (state?.stage == AppUpdateStage.Downloading || state?.stage == AppUpdateStage.Verifying) return
        pollJob?.cancel()
        state = AppUpdateUiState(
            version = update.version,
            stage = AppUpdateStage.Downloading,
            totalBytes = update.artifact.sizeBytes,
            progressText = progressText(0, update.artifact.sizeBytes),
        )
        val artifactTunnelPhase = TunnelStateBus.lastSnapshot?.phase ?: fallbackTunnelPhase()
        val preferTunnelLocalArtifactHost = artifactTunnelPhase == ConnectionPhase.Connected ||
            artifactTunnelPhase == ConnectionPhase.Degraded
        scope.launch {
            val stored = runCatching {
                withContext(Dispatchers.IO) {
                    updateController.prepareDownload(
                        update = update,
                        preferTunnelLocalArtifactHost = preferTunnelLocalArtifactHost,
                        diagnosticLog = diagnosticLog,
                    )
                }
            }.getOrNull()
            val serviceStarted = stored != null &&
                AppUpdateDownloadServiceLauncher.start(applicationContext, stored.downloadToken)
            if (stored == null || !serviceStarted) {
                if (stored != null) {
                    withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
                }
                state = AppUpdateUiState(
                    version = update.version,
                    stage = AppUpdateStage.Failed,
                    totalBytes = update.artifact.sizeBytes,
                )
            } else {
                observeStoredUpdate(stored)
            }
        }
    }

    private fun install() {
        val stored = updateController.storedDownload() ?: return
        if (!updateController.canRequestPackageInstalls()) {
            state = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
                installPermissionRequired = true,
            )
            launchInstallPermissionSettings()
            return
        }
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                updateController.stagedInstall()
                    ?: updateController.targetFile(stored.fileName)?.let { candidate ->
                        updateController.stageVerifiedDownload(candidate, stored.sha256, stored.sizeBytes)
                    }
            }
            if (file == null) {
                showUpdateFailure(stored)
                return@launch
            }
            state = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
            )
            val launched = runCatching { startInstaller(updateController.installIntent(file)) }.isSuccess
            if (!launched) showUpdateFailure(stored)
        }
    }

    companion object {
        private const val RunningUpdateStallThresholdMs = 2L * 60 * 1000
        private const val QueuedUpdateStallThresholdMs = 5L * 60 * 1000
        private const val UpdateDownloadCancelWaitRounds = 60
        private const val UpdateDownloadCancelPollMs = 100L
    }
}
