package ing.plexus.vpn.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.SystemClock
import androidx.core.content.FileProvider
import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.api.AppUpdateManifest
import ing.plexus.vpn.core.api.AppUpdateManifestParser
import ing.plexus.vpn.diagnostics.DiagnosticLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

enum class UpdateCheckSource(val wireValue: String) {
    InApp("in-app"),
    ServiceLoop("service-loop"),
    Unknown("unknown"),
}

private class UpdateHttpStatusException(val httpStatus: Int) : IOException("update host unavailable: $httpStatus")

/** Direct-distribution update control plane. The manifest and binaries are
 * fetched from the DNS-only machine hosts, never through the Cloudflare-facing
 * browser host. Artifact bytes use bounded parallel HTTP ranges inside the app
 * process; the app installs only after size and SHA-256 verification. */
class AppUpdateController(
    private val context: Context,
    private val fetcher: ManifestFetcher = OkHttpManifestFetcher(),
    private val hedgeDelayMs: Long = DefaultHedgeDelayMs,
    private val perHostBudgetMs: Long = DefaultPerHostBudgetMs,
    private val signatureVerifier: (AppUpdateManifest) -> Boolean = { AppUpdateSignatureVerifier.verify(it) },
) {
    data class Update(
        val version: String,
        val versionCode: Int,
        val abi: String,
        val artifact: AppUpdateArtifact,
        val downloadBaseUrl: String,
    ) {
        val downloadUrl: String get() = "$downloadBaseUrl/${artifact.fileName}"
    }

    data class StoredDownload(
        val version: String,
        val versionCode: Int,
        val abi: String,
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val downloadBaseUrl: String,
        val downloadToken: String,
        val state: DownloadStatus,
        val failureClass: String?,
    )

    enum class DownloadStatus(val wireValue: String) {
        Pending("pending"),
        Running("running"),
        Paused("paused"),
        Successful("successful"),
        Failed("failed"),
        Missing("missing"),
        ;

        companion object {
            fun fromWireValue(value: String): DownloadStatus? = entries.firstOrNull { it.wireValue == value }
        }
    }

    data class DownloadSnapshot(
        val status: DownloadStatus,
        val downloadedBytes: Long,
        val totalBytes: Long,
    )

    data class FetchResponse(
        val statusCode: Int,
        val body: String,
        val byteCount: Int,
    )

    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    /** Outcome of one host attempt: a signed, valid manifest always decides —
     * even when its answer is "up to date" — while every transport or
     * validation failure falls through to the other host. */
    private sealed interface HostOutcome {
        data class Decided(val update: Update?) : HostOutcome
        data class Failed(val error: IOException) : HostOutcome
    }

    /** Transport seam for the manifest fetch. Production rides OkHttp because
     * `Call.cancel()` genuinely aborts in-flight connect/read work — unlike
     * thread interruption, which blocking DNS and connect ignore — while tests
     * inject scripted fetchers to pin the hedging behaviour. */
    fun interface ManifestFetcher {
        suspend fun fetch(url: String): FetchResponse
    }

    /** Hedged manifest check: the fallback host starts as soon as the primary
     * fails or once the hedge window elapses without a decision, so one
     * stalled DNS lookup or connect can no longer eat the whole check budget.
     * Each attempt is additionally capped by its own budget, and the first
     * host producing a valid signed manifest decides — error-shaped answers
     * must never outrank a proven authentic one. */
    suspend fun checkForUpdate(
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog? = null,
        source: UpdateCheckSource = UpdateCheckSource.Unknown,
    ): Update? = supervisorScope {
        val results = Channel<HostOutcome>(capacity = UpdateHosts.size)
        val jobs = mutableListOf<Job>()
        var previousOutcome: CompletableDeferred<HostOutcome>? = null
        UpdateHosts.forEach { host ->
            val chainedTo = previousOutcome
            val outcome = CompletableDeferred<HostOutcome>()
            previousOutcome = outcome
            jobs += launch {
                if (chainedTo != null) {
                    // Hedged start: run immediately once the previous host has
                    // failed, otherwise when the hedge window passes — but stay
                    // parked entirely when that host actually decided.
                    val failedFast = withTimeoutOrNull(hedgeDelayMs) {
                        chainedTo.await() is HostOutcome.Failed
                    }
                    if (failedFast == false) return@launch
                }
                val attempt = runHostAttempt(host, currentVersionCode, supportedAbis, diagnosticLog, source)
                outcome.complete(attempt)
                results.send(attempt)
            }
        }
        var lastFailure: IOException? = null
        repeat(jobs.size) {
            when (val result = results.receive()) {
                is HostOutcome.Decided -> {
                    jobs.forEach { it.cancel() }
                    return@supervisorScope result.update
                }
                is HostOutcome.Failed -> lastFailure = result.error
            }
        }
        val failure = lastFailure ?: IOException("update host unavailable")
        diagnosticLog?.basic(
            "update.check.failed",
            "source" to source.wireValue,
            "error" to failure,
        )
        throw failure
    }

    /** Attempt timing on the monotonic clock: durations count only the time
     * the device was actually awake (`uptimeMillis`), while the realtime delta
     * additionally includes suspend. The difference is logged as device sleep
     * so a doze window no longer masquerades as a multi-minute DNS stall. */
    private class AttemptClock {
        private val startUptimeMs = SystemClock.uptimeMillis()
        private val startRealtimeMs = SystemClock.elapsedRealtime()

        fun durationMs(): Long = SystemClock.uptimeMillis() - startUptimeMs

        fun deviceSleepMs(): Long {
            val realtime = SystemClock.elapsedRealtime() - startRealtimeMs
            return (realtime - durationMs()).coerceAtLeast(0L)
        }

        fun appendTo(fields: MutableList<Pair<String, Any?>>) {
            fields += "durationMs" to durationMs()
            val sleptMs = deviceSleepMs()
            if (sleptMs >= SignificantSleepMs) fields += "deviceSleepMs" to sleptMs
        }
    }

    private suspend fun runHostAttempt(
        host: String,
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog?,
        source: UpdateCheckSource,
    ): HostOutcome {
        val hostLabel = hostLabel(host)
        val clock = AttemptClock()
        diagnosticLog?.verbose(
            "update.fetch.start",
            "source" to source.wireValue,
            "host" to hostLabel,
        )
        return try {
            val decided = withTimeoutOrNull(perHostBudgetMs) {
                attemptHost(host, hostLabel, clock, currentVersionCode, supportedAbis, diagnosticLog, source)
            }
            if (decided != null) {
                decided
            } else {
                val fields = mutableListOf<Pair<String, Any?>>(
                    "source" to source.wireValue,
                    "host" to hostLabel,
                )
                clock.appendTo(fields)
                diagnosticLog?.basic("update.fetch.timeout", *fields.toTypedArray())
                HostOutcome.Failed(IOException("update host attempt timed out"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val error = failure as? IOException ?: IOException("update host attempt failed", failure)
            val fields = mutableListOf<Pair<String, Any?>>(
                "source" to source.wireValue,
                "host" to hostLabel,
                "error" to error,
            )
            clock.appendTo(fields)
            (error as? UpdateHttpStatusException)?.let { fields += "httpStatus" to it.httpStatus }
            diagnosticLog?.verbose("update.fetch.failure", *fields.toTypedArray())
            HostOutcome.Failed(error)
        }
    }

    private suspend fun attemptHost(
        host: String,
        hostLabel: String,
        clock: AttemptClock,
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog?,
        source: UpdateCheckSource,
    ): HostOutcome.Decided {
        val response = fetcher.fetch(host + ManifestPath)
        val fields = mutableListOf<Pair<String, Any?>>(
            "source" to source.wireValue,
            "host" to hostLabel,
            "httpStatus" to response.statusCode,
            "bytes" to response.byteCount,
        )
        clock.appendTo(fields)
        diagnosticLog?.verbose("update.fetch.finish", *fields.toTypedArray())
        val manifest = AppUpdateManifestParser.parse(response.body)
        if (manifest == null) {
            diagnosticLog?.basic(
                "update.manifest.invalid",
                "source" to source.wireValue,
                "host" to hostLabel,
            )
            throw IOException("invalid update manifest")
        }
        if (!signatureVerifier(manifest)) {
            // unsigned or wrongly signed manifests are attack-shaped
            // exactly like malformed ones — TLS and the artifact hash
            // alone never proved the document came from the owner
            diagnosticLog?.basic(
                "update.manifest.signature-invalid",
                "source" to source.wireValue,
                "host" to hostLabel,
            )
            throw IOException("update manifest signature invalid")
        }
        diagnosticLog?.verbose(
            "update.manifest.parsed",
            "source" to source.wireValue,
            "host" to hostLabel,
            "manifestVersionCode" to manifest.versionCode,
            "artifactCount" to manifest.artifacts.size,
        )
        if (manifest.versionCode <= currentVersionCode) {
            diagnosticLog?.verbose(
                "update.selection",
                "source" to source.wireValue,
                "outcome" to "up-to-date",
                "currentVersionCode" to currentVersionCode,
                "manifestVersionCode" to manifest.versionCode,
            )
            return HostOutcome.Decided(null)
        }
        val (abi, artifact) = manifest.selectArtifact(supportedAbis) ?: run {
            diagnosticLog?.verbose(
                "update.selection",
                "source" to source.wireValue,
                "outcome" to "no-supported-artifact",
                "currentVersionCode" to currentVersionCode,
                "manifestVersionCode" to manifest.versionCode,
            )
            return HostOutcome.Decided(null)
        }
        val update = Update(
            version = manifest.version,
            versionCode = manifest.versionCode,
            abi = abi,
            artifact = artifact,
            downloadBaseUrl = host + DownloadsPath,
        )
        noteDiscoveredUpdate(update)
        diagnosticLog?.basic(
            "update.discovered",
            "source" to source.wireValue,
            "version" to update.version,
            "versionCode" to update.versionCode,
            "abi" to update.abi,
            "sizeBytes" to update.artifact.sizeBytes,
        )
        return HostOutcome.Decided(update)
    }

    /** Records the artifact selected for download and prepares resumable chunk
     * state. The manifest host remains the mirror fallback. While a verified
     * tunnel is active the direct edge host is preferred because the tunnel exit
     * is effectively local to it; using the ru.* Moscow relay inside the tunnel
     * would hairpin artifact bytes back across the restricted path. */
    fun prepareDownload(
        update: Update,
        preferTunnelLocalArtifactHost: Boolean = false,
        diagnosticLog: DiagnosticLog? = null,
    ): StoredDownload {
        val effectiveUpdate = if (preferTunnelLocalArtifactHost) {
            update.copy(downloadBaseUrl = PrimaryDownloadBaseUrl)
        } else {
            update
        }
        val fileName = effectiveUpdate.artifact.fileName
        val target = targetFile(fileName) ?: throw IOException("update storage unavailable")
        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) throw IOException("update storage unavailable")
        }
        val previous = storedDownload()
        val sameArtifact = previous?.let {
            it.fileName == fileName &&
                it.sha256.equals(effectiveUpdate.artifact.sha256, ignoreCase = true) &&
                it.sizeBytes == effectiveUpdate.artifact.sizeBytes
        } == true
        if (!sameArtifact) {
            previous?.let { deleteDownloadFiles(it.fileName, it.sizeBytes) }
            deleteDownloadFiles(fileName, effectiveUpdate.artifact.sizeBytes)
        }
        if (target.exists() && !target.delete()) throw IOException("stale update download is locked")
        assemblyFile(fileName)?.delete()
        deleteStagedInstall()
        val downloadToken = UUID.randomUUID().toString()
        val stored = StoredDownload(
            version = effectiveUpdate.version,
            versionCode = effectiveUpdate.versionCode,
            abi = effectiveUpdate.abi,
            fileName = fileName,
            sha256 = effectiveUpdate.artifact.sha256,
            sizeBytes = effectiveUpdate.artifact.sizeBytes,
            downloadBaseUrl = effectiveUpdate.downloadBaseUrl,
            downloadToken = downloadToken,
            state = DownloadStatus.Pending,
            failureClass = null,
        )
        val committed = preferences.edit()
            .putString(KeyVersion, stored.version)
            .putInt(KeyVersionCode, stored.versionCode)
            .putString(KeyAbi, stored.abi)
            .putString(KeyFileName, stored.fileName)
            .putString(KeySha256, stored.sha256)
            .putLong(KeySizeBytes, stored.sizeBytes)
            .putString(KeyDownloadBaseUrl, stored.downloadBaseUrl)
            .putString(KeyDownloadToken, stored.downloadToken)
            .putString(KeyDownloadState, stored.state.wireValue)
            .remove(KeyDownloadFailureClass)
            .remove(KeyDownloadId)
            .commit()
        if (!committed) throw IOException("update state unavailable")
        diagnosticLog?.basic(
            "update.download.prepare",
            "version" to stored.version,
            "artifactHost" to hostLabel(stored.downloadBaseUrl.removeSuffix(DownloadsPath)),
            "sizeBytes" to stored.sizeBytes,
            "chunks" to UpdateDownloadChunks.ranges(stored.sizeBytes).size,
            "resumeBytes" to downloadedBytes(stored),
        )
        return stored
    }

    internal fun artifactDownloadUrls(stored: StoredDownload): List<String> {
        val bases = mutableListOf(stored.downloadBaseUrl)
        UpdateHosts.map { it + DownloadsPath }
            .filterNot { it == stored.downloadBaseUrl }
            .forEach(bases::add)
        return bases.map { "$it/${stored.fileName}" }
    }

    internal fun chunkFile(fileName: String, index: Int): File? =
        targetFile(UpdateDownloadChunks.chunkFileName(fileName, index))

    internal fun noteDownloadStarted(downloadToken: String? = null) {
        if (!downloadStateMatches(downloadToken)) return
        preferences.edit()
            .putString(KeyDownloadState, DownloadStatus.Running.wireValue)
            .remove(KeyDownloadFailureClass)
            .commit()
    }

    internal fun noteDownloadSucceeded(downloadToken: String? = null) {
        if (!downloadStateMatches(downloadToken)) return
        preferences.edit()
            .putString(KeyDownloadState, DownloadStatus.Successful.wireValue)
            .remove(KeyDownloadFailureClass)
            .commit()
    }

    internal fun noteDownloadFailed(error: Throwable, downloadToken: String? = null) {
        if (!downloadStateMatches(downloadToken)) return
        preferences.edit()
            .putString(KeyDownloadState, DownloadStatus.Failed.wireValue)
            .putString(KeyDownloadFailureClass, error.javaClass.simpleName.ifBlank { "Exception" }.take(64))
            .commit()
    }

    private fun downloadStateMatches(downloadToken: String?): Boolean {
        if (!preferences.contains(KeyDownloadState)) return false
        return downloadToken == null || preferences.getString(KeyDownloadToken, null) == downloadToken
    }

    internal fun assembleDownload(stored: StoredDownload): File? {
        val target = targetFile(stored.fileName) ?: return null
        val assembly = assemblyFile(stored.fileName) ?: return null
        val ranges = UpdateDownloadChunks.ranges(stored.sizeBytes)
        ranges.forEachIndexed { index, range ->
            val chunk = chunkFile(stored.fileName, index) ?: return null
            val expected = range.endInclusive - range.start + 1L
            if (!chunk.isFile || chunk.length() != expected) return null
        }
        if (target.exists() && !target.delete()) return null
        assembly.delete()
        val assembled = runCatching {
            assembly.outputStream().buffered().use { output ->
                ranges.indices.forEach { index ->
                    chunkFile(stored.fileName, index)?.inputStream()?.buffered()?.use { input ->
                        input.copyTo(output)
                    } ?: throw IOException("update chunk missing")
                }
            }
        }.isSuccess
        if (!assembled || assembly.length() != stored.sizeBytes) {
            assembly.delete()
            return null
        }
        if (!assembly.renameTo(target)) {
            assembly.delete()
            return null
        }
        ranges.indices.forEach { index -> chunkFile(stored.fileName, index)?.delete() }
        return target
    }

    internal fun deleteDownloadFiles(stored: StoredDownload) {
        deleteDownloadFiles(stored.fileName, stored.sizeBytes)
    }

    private fun deleteDownloadFiles(fileName: String, sizeBytes: Long) {
        targetFile(fileName)?.delete()
        assemblyFile(fileName)?.delete()
        runCatching {
            UpdateDownloadChunks.ranges(sizeBytes).indices.forEach { index ->
                chunkFile(fileName, index)?.delete()
            }
        }
    }

    /** Update checks are cheap (a small JSON manifest) but must not hammer the
     * hosts: after a successful fetch the next one is due in an hour, after a
     * network failure a retry is allowed much sooner because the typical cause
     * is a transient path problem — frequently the machine host being
     * unreachable until the tunnel comes up. */
    fun updateCheckDue(nowMs: Long): Boolean {
        val lastAt = preferences.getLong(KeyLastCheckAt, 0L)
        if (lastAt <= 0L) return true
        val succeeded = preferences.getBoolean(KeyLastCheckOk, false)
        val interval = if (succeeded) CheckSuccessIntervalMs else CheckFailureIntervalMs
        return nowMs - lastAt >= interval
    }

    fun noteUpdateCheckAttempt(nowMs: Long, succeeded: Boolean) {
        preferences.edit()
            .putLong(KeyLastCheckAt, nowMs)
            .putBoolean(KeyLastCheckOk, succeeded)
            .apply()
    }

    fun discoveredUpdate(currentVersionCode: Int, supportedAbis: List<String>): Update? {
        val version = preferences.getString(KeyDiscoveredVersion, null)
        val versionCode = preferences.getInt(KeyDiscoveredVersionCode, -1)
        val abi = preferences.getString(KeyDiscoveredAbi, null)
        val fileName = preferences.getString(KeyDiscoveredFileName, null)
        val sha256 = preferences.getString(KeyDiscoveredSha256, null)
        val sizeBytes = preferences.getLong(KeyDiscoveredSizeBytes, -1L)
        val downloadBaseUrl = preferences.getString(KeyDiscoveredDownloadBaseUrl, null)
        if (version.isNullOrBlank() || version.length > 64 || versionCode <= currentVersionCode) return null
        if (abi.isNullOrBlank() || (abi != AppUpdateManifest.UniversalAbi && abi !in supportedAbis)) return null
        if (fileName.isNullOrBlank() || !safeFileName(fileName)) return null
        if (sha256.isNullOrBlank() || !Sha256Pattern.matches(sha256)) return null
        if (sizeBytes <= 0L) return null
        if (downloadBaseUrl.isNullOrBlank() || downloadBaseUrl !in UpdateHosts.map { it + DownloadsPath }) return null
        return Update(
            version = version,
            versionCode = versionCode,
            abi = abi,
            artifact = AppUpdateArtifact(fileName, sha256, sizeBytes),
            downloadBaseUrl = downloadBaseUrl,
        )
    }

    private fun noteDiscoveredUpdate(update: Update) {
        preferences.edit()
            .putString(KeyDiscoveredVersion, update.version)
            .putInt(KeyDiscoveredVersionCode, update.versionCode)
            .putString(KeyDiscoveredAbi, update.abi)
            .putString(KeyDiscoveredFileName, update.artifact.fileName)
            .putString(KeyDiscoveredSha256, update.artifact.sha256)
            .putLong(KeyDiscoveredSizeBytes, update.artifact.sizeBytes)
            .putString(KeyDiscoveredDownloadBaseUrl, update.downloadBaseUrl)
            .commit()
    }

    private fun migrateLegacyPlatformDownload() {
        if (preferences.contains(KeyDownloadState)) return
        val legacyId = preferences.getLong(KeyDownloadId, -1L)
        if (legacyId <= 0L) return
        val fileName = preferences.getString(KeyFileName, null)
        val sha256 = preferences.getString(KeySha256, null)
        val sizeBytes = preferences.getLong(KeySizeBytes, -1L)
        val metadataComplete = !fileName.isNullOrBlank() &&
            safeFileName(fileName) &&
            !sha256.isNullOrBlank() &&
            Sha256Pattern.matches(sha256) &&
            sizeBytes > 0L
        val manager = context.getSystemService(DownloadManager::class.java)
        val legacySuccessful = manager?.let { downloadManager ->
            runCatching {
                downloadManager.query(DownloadManager.Query().setFilterById(legacyId)).use { cursor ->
                    cursor.moveToFirst() &&
                        cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                        DownloadManager.STATUS_SUCCESSFUL
                }
            }.getOrDefault(false)
        } == true
        if (legacySuccessful && metadataComplete) {
            preferences.edit()
                .putString(KeyDownloadState, DownloadStatus.Successful.wireValue)
                .putString(KeyDownloadToken, LegacyDownloadToken)
                .remove(KeyDownloadFailureClass)
                .remove(KeyDownloadId)
                .commit()
        } else {
            runCatching { manager?.remove(legacyId) }
            if (metadataComplete) deleteDownloadFiles(fileName.orEmpty(), sizeBytes)
            preferences.edit()
                .remove(KeyDownloadId)
                .remove(KeyVersion)
                .remove(KeyVersionCode)
                .remove(KeyAbi)
                .remove(KeyFileName)
                .remove(KeySha256)
                .remove(KeySizeBytes)
                .remove(KeyDownloadBaseUrl)
                .remove(KeyDownloadToken)
                .remove(KeyDownloadFailureClass)
                .commit()
        }
    }

    fun storedDownload(): StoredDownload? {
        migrateLegacyPlatformDownload()
        val state = preferences.getString(KeyDownloadState, null)
            ?.let { DownloadStatus.fromWireValue(it) }
            ?: return null
        val version = preferences.getString(KeyVersion, null)
        val versionCode = preferences.getInt(KeyVersionCode, -1)
        val abi = preferences.getString(KeyAbi, null)
        val fileName = preferences.getString(KeyFileName, null)
        val sha256 = preferences.getString(KeySha256, null)
        if (version.isNullOrBlank() || versionCode <= 0 || abi.isNullOrBlank() || fileName.isNullOrBlank() || sha256.isNullOrBlank()) {
            return null
        }
        if (!safeFileName(fileName) || !Sha256Pattern.matches(sha256)) return null
        val size = preferences.getLong(KeySizeBytes, -1L)
        if (size <= 0) return null
        val downloadBaseUrl = preferences.getString(KeyDownloadBaseUrl, null) ?: PrimaryDownloadBaseUrl
        if (downloadBaseUrl !in UpdateHosts.map { it + DownloadsPath }) return null
        val downloadToken = preferences.getString(KeyDownloadToken, null)
        if (downloadToken.isNullOrBlank() || downloadToken.length > 64) return null
        return StoredDownload(
            version = version,
            versionCode = versionCode,
            abi = abi,
            fileName = fileName,
            sha256 = sha256,
            sizeBytes = size,
            downloadBaseUrl = downloadBaseUrl,
            downloadToken = downloadToken,
            state = state,
            failureClass = preferences.getString(KeyDownloadFailureClass, null)?.take(64),
        )
    }

    fun queryDownload(stored: StoredDownload): DownloadSnapshot {
        val currentState = preferences.getString(KeyDownloadState, null)
            ?.let { DownloadStatus.fromWireValue(it) }
            ?: DownloadStatus.Missing
        val status = when (currentState) {
            DownloadStatus.Successful -> {
                if (targetFile(stored.fileName)?.isFile == true || stagedInstall() != null) {
                    DownloadStatus.Successful
                } else {
                    DownloadStatus.Failed
                }
            }
            else -> currentState
        }
        return DownloadSnapshot(
            status = status,
            downloadedBytes = downloadedBytes(stored),
            totalBytes = stored.sizeBytes,
        )
    }

    private fun downloadedBytes(stored: StoredDownload): Long {
        targetFile(stored.fileName)?.takeIf { it.isFile }?.let { return it.length() }
        return UpdateDownloadChunks.ranges(stored.sizeBytes).mapIndexed { index, range ->
            val expected = range.endInclusive - range.start + 1L
            (chunkFile(stored.fileName, index)?.takeIf { it.isFile }?.length() ?: 0L).coerceAtMost(expected)
        }.sum()
    }

    fun targetFile(fileName: String): File? {
        if (!safeFileName(fileName)) return null
        val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.canonicalFile ?: return null
        val file = File(root, fileName).canonicalFile
        return if (file.parentFile?.path == root.path) file else null
    }

    private fun assemblyFile(fileName: String): File? =
        targetFile(UpdateDownloadChunks.assemblyFileName(fileName))

    fun verifyDownload(file: File, sha256: String, sizeBytes: Long?): Boolean {
        if (!file.isFile) return false
        if (sizeBytes != null && file.length() != sizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(sha256, ignoreCase = true)
    }

    /** Install-time staging into the application-private internal directory.
     * The downloaded candidate lives in the app-specific external directory,
     * which legacy-storage holders can still write on older platforms: any
     * verification performed there is a time-of-check only, and the package
     * installer re-reads the file asynchronously afterwards — the classic
     * time-of-use gap. The only sound boundary is bytes the sandbox itself
     * controls, so the candidate is copied into filesDir and the copy is what
     * gets verified; afterwards nothing short of a sandbox compromise can
     * substitute it before the installer reads. */
    fun stageVerifiedDownload(file: File, sha256: String, sizeBytes: Long): File? {
        val staged = stagedInstallFile()
        val partial = File(staged.parentFile ?: return null, StagedApkName + PartialSuffix)
        staged.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) return null
        }
        partial.delete()
        val copied = runCatching {
            file.inputStream().buffered().use { input ->
                partial.outputStream().buffered().use { output -> input.copyTo(output) }
            }
        }.isSuccess
        if (!copied || !verifyDownload(partial, sha256, sizeBytes)) {
            partial.delete()
            return null
        }
        staged.delete()
        if (!partial.renameTo(staged)) {
            partial.delete()
            return null
        }
        file.delete()
        return staged
    }

    /** The staged internal copy, when an earlier verification already placed
     * it there — installing from it needs no re-verification because the
     * sandbox is the trust boundary for the window that matters. */
    fun stagedInstall(): File? = stagedInstallFile().takeIf { it.isFile }

    private fun stagedInstallFile(): File = File(File(context.filesDir, StagedInstallDir), StagedApkName)

    private fun deleteStagedInstall() {
        runCatching {
            stagedInstallFile().delete()
            File(stagedInstallFile().parentFile, StagedApkName + PartialSuffix).delete()
        }
    }

    internal fun clearStoredDownloadIfCurrent(downloadToken: String): Boolean {
        if (preferences.getString(KeyDownloadToken, null) != downloadToken) return false
        clearStoredDownload()
        return true
    }

    fun clearStoredDownload() {
        val fileName = preferences.getString(KeyFileName, null)
        val sizeBytes = preferences.getLong(KeySizeBytes, -1L)
        if (!fileName.isNullOrBlank() && sizeBytes > 0L) {
            deleteDownloadFiles(fileName, sizeBytes)
        }
        deleteStagedInstall()
        preferences.edit()
            .remove(KeyDownloadId)
            .remove(KeyVersion)
            .remove(KeyVersionCode)
            .remove(KeyAbi)
            .remove(KeyFileName)
            .remove(KeySha256)
            .remove(KeySizeBytes)
            .remove(KeyDownloadBaseUrl)
            .remove(KeyDownloadToken)
            .remove(KeyDownloadState)
            .remove(KeyDownloadFailureClass)
            .commit()
    }

    fun canRequestPackageInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + UpdateProviderSuffix, file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, ApkMimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private class OkHttpManifestFetcher : ManifestFetcher {
        private val client = OkHttpClient.Builder()
            .connectTimeout(ConnectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(ReadTimeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        override suspend fun fetch(url: String): FetchResponse {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "plexus-vpn-android/0.3")
                .build()
            val response = executeSuspending(request)
            return withContext(Dispatchers.IO) {
                response.use { active ->
                    if (active.code !in 200..299) throw UpdateHttpStatusException(active.code)
                    val bytes = active.body.byteStream().use { readLimited(it, MaxManifestBytes) }
                    FetchResponse(active.code, bytes.decodeToString(), bytes.size)
                }
            }
        }

        /** enqueue-backed suspension: cancelling the coroutine cancels the
         * call, and OkHttp genuinely aborts in-flight socket work — unlike
         * thread interruption, which blocking DNS and connect ignore. */
        private suspend fun executeSuspending(request: Request): Response =
            suspendCancellableCoroutine { continuation ->
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isActive) {
                            continuation.resume(response)
                        } else {
                            response.close()
                        }
                    }
                })
            }

        private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("update manifest too large")
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }
    }

    private fun hostLabel(host: String): String = host.removePrefix("https://")

    private fun safeFileName(fileName: String): Boolean =
        fileName.isNotBlank() && !fileName.contains('/') && !fileName.contains('\\') && !fileName.contains("..")

    companion object {
        private const val PreferencesName = "app_update"
        private const val KeyDownloadId = "download_id"
        private const val KeyVersion = "version"
        private const val KeyVersionCode = "version_code"
        private const val KeyAbi = "abi"
        private const val KeyFileName = "file_name"
        private const val KeySha256 = "sha256"
        private const val KeySizeBytes = "size_bytes"
        private const val KeyDownloadBaseUrl = "download_base_url"
        private const val KeyDownloadToken = "download_token"
        private const val KeyDownloadState = "download_state"
        private const val KeyDownloadFailureClass = "download_failure_class"
        private const val KeyLastCheckAt = "last_check_at"
        private const val KeyLastCheckOk = "last_check_ok"
        private const val KeyDiscoveredVersion = "discovered_version"
        private const val KeyDiscoveredVersionCode = "discovered_version_code"
        private const val KeyDiscoveredAbi = "discovered_abi"
        private const val KeyDiscoveredFileName = "discovered_file_name"
        private const val KeyDiscoveredSha256 = "discovered_sha256"
        private const val KeyDiscoveredSizeBytes = "discovered_size_bytes"
        private const val KeyDiscoveredDownloadBaseUrl = "discovered_download_base_url"
        private const val CheckSuccessIntervalMs = 60L * 60L * 1000L
        private const val CheckFailureIntervalMs = 10L * 60L * 1000L
        private const val ManifestPath = "/downloads/latest.json"
        private const val DownloadsPath = "/downloads"
        private const val ApkMimeType = "application/vnd.android.package-archive"
        private const val UpdateProviderSuffix = ".updates.provider"
        private const val StagedInstallDir = "install"
        private const val StagedApkName = "update.apk"
        private const val PartialSuffix = ".partial"
        private const val MaxManifestBytes = 64 * 1024
        private const val ConnectTimeoutMs = 8_000L
        private const val ReadTimeoutMs = 5_000L
        private const val DefaultHedgeDelayMs = 3_000L
        private const val DefaultPerHostBudgetMs = 12_000L
        private const val SignificantSleepMs = 500L
        private const val LegacyDownloadToken = "legacy-platform-download"
        private const val PrimaryDownloadBaseUrl = "https://api.plexus.ing$DownloadsPath"
        private val UpdateHosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
        private val Sha256Pattern = Regex("[0-9a-fA-F]{64}")
    }
}
