package ing.plexus.vpn.vpn

import android.content.Context
import ing.plexus.vpn.core.config.DnsFilterArtifactValidator
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Prepares the bundled DNS-filter geosite in private storage. The APK asset
 * stays compressed; xray needs a seekable plain `.dat` file inside the asset
 * directory. Preparation is deliberately fail-open: callers receive null on a
 * missing/corrupt asset and compile the tunnel without filtering instead of
 * making VPN connectivity depend on list data. */
class DnsFilterArtifactStore(
    private val filesDir: File,
    private val openAsset: (String) -> InputStream,
) {
    constructor(context: Context) : this(context.filesDir, { path -> context.assets.open(path) })

    data class Prepared(
        val assetDirectory: File,
        val reusedExistingArtifact: Boolean,
    )

    private var cachedCompressedSha256: String? = null
    private var cachedPrepared: Prepared? = null

    @Synchronized
    fun prepare(): Prepared? {
        val manifest = readManifest() ?: return null
        if (manifest["format"] != "1" || manifest["file"] != "plexus-filter.datgz" ||
            manifest["uncompressedFile"] != ArtifactFileName
        ) {
            return null
        }
        val compressedSha256 = manifest["compressedSha256"]?.takeIf(::isSha256) ?: return null
        val uncompressedSha256 = manifest["uncompressedSha256"]?.takeIf(::isSha256) ?: return null
        val compressedBytes = manifest["compressedBytes"]?.toLongOrNull() ?: return null
        val uncompressedBytes = manifest["uncompressedBytes"]?.toLongOrNull() ?: return null
        if (compressedBytes !in 1..MaxCompressedBytes ||
            uncompressedBytes !in 1..DnsFilterArtifactValidator.MaxArtifactBytes.toLong()
        ) {
            return null
        }

        val directory = File(filesDir, RuntimeDirectoryName)
        val target = File(directory, ArtifactFileName)
        val marker = File(directory, MarkerFileName)
        val cached = cachedPrepared
        if (cachedCompressedSha256 == compressedSha256 && cached != null &&
            cached.assetDirectory == directory && target.isFile && target.length() == uncompressedBytes
        ) {
            return cached.copy(reusedExistingArtifact = true)
        }
        cachedCompressedSha256 = null
        cachedPrepared = null
        val existingValid = validateInstalledArtifact(target, uncompressedBytes, uncompressedSha256)
        if (existingValid && marker.readTextOrNull()?.trim() == compressedSha256) {
            return Prepared(assetDirectory = directory, reusedExistingArtifact = true).also {
                cachedCompressedSha256 = compressedSha256
                cachedPrepared = it
            }
        }

        val extracted = runCatching {
            val compressed = readAssetBytes(CompressedAssetName, compressedBytes)
            if (sha256(compressed) != compressedSha256) error("compressed artifact hash mismatch")
            decompressBounded(compressed, uncompressedBytes)
        }.getOrNull() ?: return if (existingValid) {
            Prepared(assetDirectory = directory, reusedExistingArtifact = true)
        } else {
            null
        }
        if (sha256(extracted) != uncompressedSha256) {
            return if (existingValid) Prepared(directory, reusedExistingArtifact = true) else null
        }
        if (!DnsFilterArtifactValidator.validate(extracted).valid) {
            return if (existingValid) Prepared(directory, reusedExistingArtifact = true) else null
        }

        if (!directory.isDirectory && !directory.mkdirs()) return null
        val temporary = File(directory, "$ArtifactFileName.tmp")
        val markerTemporary = File(directory, "$MarkerFileName.tmp")
        return try {
            writeFileSync(temporary, extracted)
            if (!temporary.renameTo(target)) {
                if (target.exists() && !target.delete()) error("could not replace artifact")
                if (!temporary.renameTo(target)) error("could not install artifact")
            }
            writeFileSync(markerTemporary, compressedSha256.toByteArray(Charsets.US_ASCII))
            if (!markerTemporary.renameTo(marker)) {
                if (marker.exists() && !marker.delete()) error("could not replace artifact marker")
                if (!markerTemporary.renameTo(marker)) error("could not install artifact marker")
            }
            Prepared(assetDirectory = directory, reusedExistingArtifact = false).also {
                cachedCompressedSha256 = compressedSha256
                cachedPrepared = it
            }
        } catch (_: Exception) {
            temporary.delete()
            markerTemporary.delete()
            if (existingValid) Prepared(assetDirectory = directory, reusedExistingArtifact = true) else null
        }
    }

    private fun validateInstalledArtifact(file: File, expectedBytes: Long, expectedSha256: String): Boolean {
        if (!file.isFile || file.length() != expectedBytes) return false
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        return sha256(bytes) == expectedSha256 && DnsFilterArtifactValidator.validate(bytes).valid
    }

    private fun readManifest(): Map<String, String>? {
        val text = runCatching {
            openAsset(ManifestAssetName).use { input -> input.readBytes().decodeToString() }
        }.getOrNull() ?: return null
        val values = mutableMapOf<String, String>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val separator = trimmed.indexOf('=')
            if (separator > 0) values[trimmed.substring(0, separator)] = trimmed.substring(separator + 1)
        }
        return values
    }

    private fun readAssetBytes(path: String, expectedBytes: Long): ByteArray {
        val bytes = openAsset(path).use { input -> input.readBytes() }
        if (bytes.size.toLong() != expectedBytes) error("asset size mismatch")
        return bytes
    }

    private fun decompressBounded(compressed: ByteArray, expectedBytes: Long): ByteArray {
        val output = java.io.ByteArrayOutputStream(expectedBytes.coerceAtMost(8L * 1024L * 1024L).toInt())
        val buffer = ByteArray(32 * 1024)
        var written = 0L
        GZIPInputStream(ByteArrayInputStream(compressed)).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                written += read
                if (written > expectedBytes || written > DnsFilterArtifactValidator.MaxArtifactBytes) {
                    error("decompressed artifact too large")
                }
                output.write(buffer, 0, read)
            }
        }
        if (written != expectedBytes) error("decompressed artifact size mismatch")
        return output.toByteArray()
    }

    private fun writeFileSync(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }

    private fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun File.readTextOrNull(): String? = runCatching { readText() }.getOrNull()

    private companion object {
        const val AssetDirectoryName = "dns-filter"
        const val CompressedAssetName = "$AssetDirectoryName/plexus-filter.datgz"
        const val ManifestAssetName = "$AssetDirectoryName/plexus-filter.manifest"
        const val RuntimeDirectoryName = "dns-filter"
        const val ArtifactFileName = "plexus-filter.dat"
        const val MarkerFileName = "plexus-filter.sha256"
        const val MaxCompressedBytes = 16L * 1024L * 1024L
    }
}
