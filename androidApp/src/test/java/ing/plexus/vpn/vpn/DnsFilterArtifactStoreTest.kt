package ing.plexus.vpn.vpn

import ing.plexus.vpn.core.config.DnsFilterArtifactValidator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DnsFilterArtifactStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `prepare extracts validates and reuses bundled artifact`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val files = temporaryFolder.newFolder()
        var compressedOpens = 0
        val store = DnsFilterArtifactStore(files) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(manifest(compressed, artifact))
                path.endsWith("plexus-filter.datgz") -> {
                    compressedOpens++
                    ByteArrayInputStream(compressed)
                }
                else -> throw FileNotFoundException(path)
            }
        }

        val first = store.prepare()
        val second = store.prepare()

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(false, first?.reusedExistingArtifact)
        assertEquals(true, second?.reusedExistingArtifact)
        assertEquals(1, compressedOpens)
        assertTrue(File(files, "dns-filter/plexus-filter.dat").isFile)
        assertTrue(File(files, "dns-filter/plexus-filter.dat").readBytes().contentEquals(artifact))
        assertFalse(File(files, "dns-filter/plexus-filter.dat.tmp").exists())
    }

    @Test
    fun `missing manifest fails open without artifact`() {
        val store = DnsFilterArtifactStore(temporaryFolder.newFolder()) { path ->
            throw FileNotFoundException(path)
        }

        assertNull(store.prepare())
    }

    @Test
    fun `corrupt compressed hash fails open without artifact`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val wrongManifest = manifest(compressed, artifact).decodeToString().replace(
            sha256(compressed),
            "0".repeat(64),
        ).encodeToByteArray()
        val store = DnsFilterArtifactStore(temporaryFolder.newFolder()) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(wrongManifest)
                path.endsWith("plexus-filter.datgz") -> ByteArrayInputStream(compressed)
                else -> throw FileNotFoundException(path)
            }
        }

        assertNull(store.prepare())
    }

    @Test
    fun `unsupported manifest format fails open without artifact`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val wrongManifest = manifest(compressed, artifact).decodeToString()
            .replace("format=1", "format=2")
            .encodeToByteArray()
        val store = DnsFilterArtifactStore(temporaryFolder.newFolder()) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(wrongManifest)
                path.endsWith("plexus-filter.datgz") -> ByteArrayInputStream(compressed)
                else -> throw FileNotFoundException(path)
            }
        }

        assertNull(store.prepare())
    }

    @Test
    fun `corrupt installed artifact is replaced from valid asset`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val files = temporaryFolder.newFolder()
        val runtime = File(files, "dns-filter")
        assertTrue(runtime.mkdirs())
        File(runtime, "plexus-filter.dat").writeBytes(byteArrayOf(1, 2, 3))
        val store = DnsFilterArtifactStore(files) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(manifest(compressed, artifact))
                path.endsWith("plexus-filter.datgz") -> ByteArrayInputStream(compressed)
                else -> throw FileNotFoundException(path)
            }
        }

        val prepared = store.prepare()

        assertNotNull(prepared)
        assertTrue(File(runtime, "plexus-filter.dat").readBytes().contentEquals(artifact))
    }

    @Test
    fun `new store reuses valid installed artifact without reopening compressed asset`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val files = temporaryFolder.newFolder()
        var compressedOpens = 0
        val openAsset: (String) -> ByteArrayInputStream = { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(manifest(compressed, artifact))
                path.endsWith("plexus-filter.datgz") -> {
                    compressedOpens++
                    ByteArrayInputStream(compressed)
                }
                else -> throw FileNotFoundException(path)
            }
        }

        assertNotNull(DnsFilterArtifactStore(files, openAsset).prepare())
        assertEquals(1, compressedOpens)

        val restarted = DnsFilterArtifactStore(files, openAsset).prepare()

        assertNotNull(restarted)
        assertEquals(true, restarted?.reusedExistingArtifact)
        assertEquals(1, compressedOpens)
    }

    @Test
    fun `valid installed artifact is fallback when bundled asset is corrupt`() {
        val artifact = validArtifact()
        val compressed = gzip(artifact)
        val files = temporaryFolder.newFolder()
        val runtime = File(files, "dns-filter")
        assertTrue(runtime.mkdirs())
        File(runtime, "plexus-filter.dat").writeBytes(artifact)
        File(runtime, "plexus-filter.sha256").writeText(sha256(compressed))
        val corruptCompressed = compressed.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        val store = DnsFilterArtifactStore(files) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> ByteArrayInputStream(manifest(compressed, artifact))
                path.endsWith("plexus-filter.datgz") -> ByteArrayInputStream(corruptCompressed)
                else -> throw FileNotFoundException(path)
            }
        }

        val prepared = store.prepare()

        assertNotNull(prepared)
        assertEquals(true, prepared?.reusedExistingArtifact)
        assertTrue(File(runtime, "plexus-filter.dat").readBytes().contentEquals(artifact))
    }

    @Test
    fun `prepare extracts the real bundled artifact`() {
        val compressedFile = listOf(
            File("src/full/assets/dns-filter/plexus-filter.datgz"),
            File("androidApp/src/full/assets/dns-filter/plexus-filter.datgz"),
        ).firstOrNull(File::isFile) ?: error("bundled compressed artifact not found")
        val manifestFile = File(compressedFile.parentFile, "plexus-filter.manifest")
        val files = temporaryFolder.newFolder()
        val store = DnsFilterArtifactStore(files) { path ->
            when {
                path.endsWith("plexus-filter.manifest") -> manifestFile.inputStream()
                path.endsWith("plexus-filter.datgz") -> compressedFile.inputStream()
                else -> throw FileNotFoundException(path)
            }
        }

        val prepared = store.prepare()

        assertNotNull(prepared)
        assertTrue(File(files, "dns-filter/plexus-filter.dat").isFile)
    }

    @Test
    fun `bundled artifact matches manifest and passes structural validation`() {
        val compressedFile = listOf(
            File("src/full/assets/dns-filter/plexus-filter.datgz"),
            File("androidApp/src/full/assets/dns-filter/plexus-filter.datgz"),
        ).firstOrNull(File::isFile) ?: error("bundled compressed artifact not found")
        val manifestFile = File(compressedFile.parentFile, "plexus-filter.manifest")
        val manifest = manifestFile.readLines().mapNotNull { line ->
            val separator = line.indexOf('=')
            if (separator > 0) line.substring(0, separator) to line.substring(separator + 1) else null
        }.toMap()
        val compressed = compressedFile.readBytes()
        val artifact = GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }

        assertEquals(manifest["compressedBytes"], compressed.size.toString())
        assertEquals(manifest["uncompressedBytes"], artifact.size.toString())
        assertEquals(manifest["compressedSha256"], sha256(compressed))
        assertEquals(manifest["uncompressedSha256"], sha256(artifact))
        val result = DnsFilterArtifactValidator.validate(artifact)
        assertTrue(result.error.orEmpty(), result.valid)
        assertEquals(manifest["adTrackEntries"]?.toInt(), result.categoryCounts["ADTRACK"])
        assertEquals(manifest["adWildcardEntries"]?.toInt(), result.categoryCounts["ADWILD"])
        assertEquals(manifest["adExceptionEntries"]?.toInt(), result.categoryCounts["ADEX"])
        assertEquals(manifest["threatEntries"]?.toInt(), result.categoryCounts["THREAT"])
        val regexEntries = regexEntries(artifact)
        assertTrue("expected wildcard/exception regex entries", regexEntries.isNotEmpty())
        regexEntries.forEach(Pattern::compile)
    }

    private fun manifest(compressed: ByteArray, artifact: ByteArray): ByteArray = (
        "format=1\n" +
            "file=plexus-filter.datgz\n" +
            "uncompressedFile=plexus-filter.dat\n" +
            "compressedBytes=${compressed.size}\n" +
            "uncompressedBytes=${artifact.size}\n" +
            "compressedSha256=${sha256(compressed)}\n" +
            "uncompressedSha256=${sha256(artifact)}\n"
        ).encodeToByteArray()

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }

    private class ProtoField(
        val number: Int,
        val wireType: Int,
        val varintValue: Long,
        val bytesValue: ByteArray,
    )

    private fun protoFields(bytes: ByteArray): List<ProtoField> {
        var offset = 0
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                check(offset < bytes.size) { "truncated protobuf varint" }
                val byte = bytes[offset++].toInt() and 0xff
                result = result or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
                check(shift < 64) { "overflowing protobuf varint" }
            }
        }

        val fields = mutableListOf<ProtoField>()
        while (offset < bytes.size) {
            val key = readVarint()
            val number = (key ushr 3).toInt()
            when (val wireType = (key and 7).toInt()) {
                0 -> fields += ProtoField(number, wireType, readVarint(), ByteArray(0))
                1 -> {
                    check(bytes.size - offset >= 8) { "truncated protobuf fixed64" }
                    fields += ProtoField(number, wireType, 0, ByteArray(0))
                    offset += 8
                }
                5 -> {
                    check(bytes.size - offset >= 4) { "truncated protobuf fixed32" }
                    fields += ProtoField(number, wireType, 0, ByteArray(0))
                    offset += 4
                }
                2 -> {
                    val length = readVarint()
                    check(length <= bytes.size.toLong() - offset) { "truncated protobuf bytes" }
                    val end = offset + length.toInt()
                    fields += ProtoField(number, wireType, 0, bytes.copyOfRange(offset, end))
                    offset = end
                }
                else -> error("unsupported protobuf wire type $wireType")
            }
        }
        return fields
    }

    private fun regexEntries(artifact: ByteArray): List<String> {
        val result = mutableListOf<String>()
        protoFields(artifact)
            .filter { it.number == 1 && it.wireType == 2 }
            .forEach { geosite ->
                protoFields(geosite.bytesValue)
                    .filter { it.number == 2 && it.wireType == 2 }
                    .forEach { domain ->
                        val fields = protoFields(domain.bytesValue)
                        val kind = fields.firstOrNull { it.number == 1 && it.wireType == 0 }?.varintValue
                        val value = fields.firstOrNull { it.number == 2 && it.wireType == 2 }
                            ?.bytesValue?.decodeToString()
                        if (kind == 1L && value != null) result += value
                    }
            }
        return result
    }

    private fun validArtifact(): ByteArray {
        fun varint(value: Int): ByteArray {
            var remaining = value
            var out = ByteArray(0)
            while (remaining >= 0x80) {
                out += ((remaining and 0x7f) or 0x80).toByte()
                remaining = remaining ushr 7
            }
            return out + remaining.toByte()
        }
        fun lengthField(number: Int, payload: ByteArray): ByteArray =
            varint((number shl 3) or 2) + varint(payload.size) + payload
        fun domain(value: String): ByteArray =
            byteArrayOf(0x08, 0x02) + lengthField(2, value.encodeToByteArray())
        fun entry(code: String, value: String): ByteArray =
            lengthField(1, lengthField(1, code.encodeToByteArray()) + lengthField(2, domain(value)))
        return entry("ADTRACK", "ads.example") +
            entry("ADWILD", "wild.example") +
            entry("ADEX", "good.example") +
            entry("THREAT", "bad.example")
    }
}
