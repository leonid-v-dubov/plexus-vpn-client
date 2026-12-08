package ing.plexus.vpn.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.api.AppUpdateManifestParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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

    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    private val downloadManager: DownloadManager? = context.getSystemService(DownloadManager::class.java)

    fun checkForUpdate(currentVersionCode: Int, supportedAbis: List<String>): Update? {
        var lastFailure: IOException? = null
        UpdateHosts.forEach { host ->
            try {
                val body = fetch(host + ManifestPath)
                val manifest = AppUpdateManifestParser.parse(body)
                    ?: throw IOException("invalid update manifest")
                if (manifest.versionCode <= currentVersionCode) return null
                val (abi, artifact) = manifest.selectArtifact(supportedAbis) ?: return null
                return Update(
                    version = manifest.version,
                    versionCode = manifest.versionCode,
                    abi = abi,
                    artifact = artifact,
                    downloadBaseUrl = host + DownloadsPath,
                )
            } catch (failure: IOException) {
                lastFailure = failure
            }
        }
        throw lastFailure ?: IOException("update host unavailable")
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

    fun clearStoredDownload() {
        preferences.edit().clear().apply()
    }

    fun canRequestPackageInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + UpdateProviderSuffix, file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, ApkMimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun fetch(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "plexus-vpn-android/0.3")
        return try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("update host unavailable: $code")
            connection.inputStream.use { readLimited(it, MaxManifestBytes) }
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): String {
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
        return output.toByteArray().decodeToString()
    }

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
        private const val CheckSuccessIntervalMs = 60L * 60L * 1000L
        private const val CheckFailureIntervalMs = 10L * 60L * 1000L
        private const val ManifestPath = "/downloads/latest.json"
        private const val DownloadsPath = "/downloads"
        private const val ApkMimeType = "application/vnd.android.package-archive"
        private const val UpdateProviderSuffix = ".updates.provider"
        private const val MaxManifestBytes = 64 * 1024
        private const val DefaultDownloadBaseUrl = "https://api.plexus.ing$DownloadsPath"
        private val UpdateHosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
    }
}
