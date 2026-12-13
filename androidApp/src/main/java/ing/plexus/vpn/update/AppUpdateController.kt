package ing.plexus.vpn.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.api.AppUpdateManifest
import ing.plexus.vpn.core.api.AppUpdateManifestParser
import ing.plexus.vpn.diagnostics.DiagnosticLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class UpdateCheckSource(val wireValue: String) {
    InApp("in-app"),
    ServiceLoop("service-loop"),
    Unknown("unknown"),
}

private class UpdateHttpStatusException(val httpStatus: Int) : IOException("update host unavailable: $httpStatus")

class UpdateOverallTimeoutException : IOException("overall update check timeout")

/** Direct-distribution update control plane. The manifest and binaries are
 * fetched from the DNS-only machine hosts, never through the Cloudflare-facing
 * browser host. Downloads themselves are delegated to the platform
 * DownloadManager; the app installs only after size and SHA-256 verification. */
class AppUpdateController(private val context: Context) {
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
        val downloadId: Long,
        val version: String,
        val versionCode: Int,
        val abi: String,
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val downloadBaseUrl: String,
    )

    enum class DownloadStatus {
        Pending,
        Running,
        Paused,
        Successful,
        Failed,
        Missing,
    }

    data class DownloadSnapshot(
        val status: DownloadStatus,
        val downloadedBytes: Long,
        val totalBytes: Long,
    )

    private data class FetchResponse(
        val statusCode: Int,
        val body: String,
        val byteCount: Int,
    )

    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    private val downloadManager: DownloadManager? = context.getSystemService(DownloadManager::class.java)

    fun checkForUpdate(
        currentVersionCode: Int,
        supportedAbis: List<String>,
        diagnosticLog: DiagnosticLog? = null,
        source: UpdateCheckSource = UpdateCheckSource.Unknown,
        throwIfCancelled: () -> Unit = {},
        overallDeadlineMs: Long? = null,
    ): Update? {
        var lastFailure: IOException? = null
        UpdateHosts.forEach { host ->
            throwIfPastDeadline(overallDeadlineMs, throwIfCancelled)
            val hostLabel = hostLabel(host)
            val startedAtNanos = System.nanoTime()
            diagnosticLog?.verbose(
                "update.fetch.start",
                "source" to source.wireValue,
                "host" to hostLabel,
            )
            try {
                val response = fetch(host + ManifestPath, throwIfCancelled, overallDeadlineMs)
                diagnosticLog?.verbose(
                    "update.fetch.finish",
                    "source" to source.wireValue,
                    "host" to hostLabel,
                    "httpStatus" to response.statusCode,
                    "bytes" to response.byteCount,
                    "durationMs" to elapsedMs(startedAtNanos),
                )
                val manifest = AppUpdateManifestParser.parse(response.body)
                if (manifest == null) {
                    diagnosticLog?.basic(
                        "update.manifest.invalid",
                        "source" to source.wireValue,
                        "host" to hostLabel,
                    )
                    throw IOException("invalid update manifest")
                }
                if (!AppUpdateSignatureVerifier.verify(manifest)) {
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
                    return null
                }
                val (abi, artifact) = manifest.selectArtifact(supportedAbis) ?: run {
                    diagnosticLog?.verbose(
                        "update.selection",
                        "source" to source.wireValue,
                        "outcome" to "no-supported-artifact",
                        "currentVersionCode" to currentVersionCode,
                        "manifestVersionCode" to manifest.versionCode,
                    )
                    return null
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
                return update
            } catch (timeout: UpdateOverallTimeoutException) {
                diagnosticLog?.basic(
                    "update.fetch.timeout",
                    "source" to source.wireValue,
                    "host" to hostLabel,
                    "durationMs" to elapsedMs(startedAtNanos),
                )
                throw timeout
            } catch (failure: IOException) {
                lastFailure = failure
                val fields = mutableListOf<Pair<String, Any?>>(
                    "source" to source.wireValue,
                    "host" to hostLabel,
                    "error" to failure,
                    "durationMs" to elapsedMs(startedAtNanos),
                )
                (failure as? UpdateHttpStatusException)?.let { fields += "httpStatus" to it.httpStatus }
                diagnosticLog?.verbose("update.fetch.failure", *fields.toTypedArray())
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

    fun startDownload(update: Update): Long {
        val manager = downloadManager ?: throw IOException("download manager unavailable")
        val target = targetFile(update.artifact.fileName) ?: throw IOException("update storage unavailable")
        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) throw IOException("update storage unavailable")
        }
        if (target.exists() && !target.delete()) throw IOException("stale update download is locked")
        val request = DownloadManager.Request(Uri.parse(update.downloadUrl))
            .setTitle("Plexus VPN ${update.version}")
            .setMimeType(ApkMimeType)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, update.artifact.fileName)
        val id = manager.enqueue(request)
        preferences.edit()
            .putLong(KeyDownloadId, id)
            .putString(KeyVersion, update.version)
            .putInt(KeyVersionCode, update.versionCode)
            .putString(KeyAbi, update.abi)
            .putString(KeyFileName, update.artifact.fileName)
            .putString(KeySha256, update.artifact.sha256)
            .putLong(KeySizeBytes, update.artifact.sizeBytes)
            .putString(KeyDownloadBaseUrl, update.downloadBaseUrl)
            .apply()
        return id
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

    fun storedDownload(): StoredDownload? {
        val id = preferences.getLong(KeyDownloadId, -1L)
        val version = preferences.getString(KeyVersion, null)
        val versionCode = preferences.getInt(KeyVersionCode, -1)
        val abi = preferences.getString(KeyAbi, null)
        val fileName = preferences.getString(KeyFileName, null)
        val sha256 = preferences.getString(KeySha256, null)
        if (id <= 0 || version.isNullOrBlank() || versionCode <= 0 || abi.isNullOrBlank() || fileName.isNullOrBlank() || sha256.isNullOrBlank()) {
            return null
        }
        if (!safeFileName(fileName)) return null
        val size = preferences.getLong(KeySizeBytes, -1L)
        if (size <= 0) return null
        val downloadBaseUrl = preferences.getString(KeyDownloadBaseUrl, null) ?: DefaultDownloadBaseUrl
        return StoredDownload(id, version, versionCode, abi, fileName, sha256, size, downloadBaseUrl)
    }

    fun queryDownload(downloadId: Long): DownloadSnapshot {
        val manager = downloadManager ?: return DownloadSnapshot(DownloadStatus.Missing, 0, 0)
        val cursor = manager.query(DownloadManager.Query().setFilterById(downloadId))
        cursor.use {
            if (!it.moveToFirst()) return DownloadSnapshot(DownloadStatus.Missing, 0, 0)
            val status = when (it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_PENDING -> DownloadStatus.Pending
                DownloadManager.STATUS_RUNNING -> DownloadStatus.Running
                DownloadManager.STATUS_PAUSED -> DownloadStatus.Paused
                DownloadManager.STATUS_SUCCESSFUL -> DownloadStatus.Successful
                else -> DownloadStatus.Failed
            }
            return DownloadSnapshot(
                status = status,
                downloadedBytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                totalBytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
            )
        }
    }

    fun cancelDownload(downloadId: Long) {
        runCatching { downloadManager?.remove(downloadId) }
    }

    fun targetFile(fileName: String): File? {
        if (!safeFileName(fileName)) return null
        val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.canonicalFile ?: return null
        val file = File(root, fileName).canonicalFile
        return if (file.parentFile?.path == root.path) file else null
    }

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

    fun clearStoredDownload() {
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
            .apply()
    }

    fun canRequestPackageInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + UpdateProviderSuffix, file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, ApkMimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun fetch(url: String, throwIfCancelled: () -> Unit, overallDeadlineMs: Long?): FetchResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 5_000
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "plexus-vpn-android/0.3")
        return try {
            throwIfPastDeadline(overallDeadlineMs, throwIfCancelled)
            val code = connection.responseCode
            throwIfPastDeadline(overallDeadlineMs, throwIfCancelled)
            if (code !in 200..299) throw UpdateHttpStatusException(code)
            val body = connection.inputStream.use { readLimited(it, MaxManifestBytes, throwIfCancelled, overallDeadlineMs) }
            FetchResponse(code, body.decodeToString(), body.size)
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(
        input: InputStream,
        maxBytes: Int,
        throwIfCancelled: () -> Unit,
        overallDeadlineMs: Long?,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            throwIfPastDeadline(overallDeadlineMs, throwIfCancelled)
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("update manifest too large")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun throwIfPastDeadline(overallDeadlineMs: Long?, throwIfCancelled: () -> Unit) {
        throwIfCancelled()
        if (overallDeadlineMs != null && System.currentTimeMillis() >= overallDeadlineMs) throw UpdateOverallTimeoutException()
    }

    private fun elapsedMs(startedAtNanos: Long): Long = (System.nanoTime() - startedAtNanos) / 1_000_000L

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
        private const val DefaultDownloadBaseUrl = "https://api.plexus.ing$DownloadsPath"
        private val UpdateHosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
        private val Sha256Pattern = Regex("[0-9a-fA-F]{64}")
    }
}
