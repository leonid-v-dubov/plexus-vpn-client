package ing.plexus.vpn.core.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DnsFilterArtifactValidatorTest {
    @Test
    fun acceptsRequiredNonEmptyCategories() {
        val artifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domain("bad.example"), domain("scam.example")),
        )

        val result = DnsFilterArtifactValidator.validate(artifact)

        assertTrue(result.valid, result.error)
        assertEquals(1, result.categoryCounts["ADTRACK"])
        assertEquals(1, result.categoryCounts["ADWILD"])
        assertEquals(1, result.categoryCounts["ADEX"])
        assertEquals(2, result.categoryCounts["THREAT"])
    }

    @Test
    fun acceptsXrayDownloadedArtifactGuardHeader() {
        val artifact = byteArrayOf(0x12, 0x01, 0x00) + artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domain("bad.example")),
        )

        assertTrue(DnsFilterArtifactValidator.validate(artifact).valid)
    }

    @Test
    fun rejectsMissingRequiredCategory() {
        val artifact = rawArtifact("ADTRACK" to listOf(domain("ads.example")))

        val result = DnsFilterArtifactValidator.validate(artifact)

        assertFalse(result.valid)
        assertEquals("required category missing", result.error)
    }

    @Test
    fun rejectsTruncatedProtobuf() {
        val artifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domain("bad.example")),
        )

        assertFalse(DnsFilterArtifactValidator.validate(artifact.copyOf(artifact.size - 1)).valid)
    }

    @Test
    fun rejectsInvalidUtf8DomainValue() {
        val artifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domainBytes(byteArrayOf(0xc0.toByte(), 0xaf.toByte()))),
        )

        assertFalse(DnsFilterArtifactValidator.validate(artifact).valid)
    }

    @Test
    fun rejectsEmptyRequiredCategory() {
        val artifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to emptyList(),
        )

        assertFalse(DnsFilterArtifactValidator.validate(artifact).valid)
    }


    @Test
    fun rejectsOverflowingLengthInsteadOfResynchronizing() {
        val validArtifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domain("bad.example")),
        )
        val hugeLengthVarint = ByteArray(9) { 0x80.toByte() } + byteArrayOf(0x01)
        val malformed = byteArrayOf(0x12) + hugeLengthVarint + validArtifact

        assertFalse(DnsFilterArtifactValidator.validate(malformed).valid)
    }

    @Test
    fun rejectsDuplicateCategory() {
        val artifact = artifact(
            "ADTRACK" to listOf(domain("ads.example")),
            "THREAT" to listOf(domain("bad.example")),
            "THREAT" to listOf(domain("other.example")),
        )

        assertFalse(DnsFilterArtifactValidator.validate(artifact).valid)
    }

    @Test
    fun rejectsInvalidUtf8CategoryCode() {
        val entry = lengthField(1, byteArrayOf(0xc0.toByte(), 0xaf.toByte())) + lengthField(2, domain("bad.example"))
        val artifact = artifact("ADTRACK" to listOf(domain("ads.example"))) + lengthField(1, entry)

        assertFalse(DnsFilterArtifactValidator.validate(artifact).valid)
    }

    private fun artifact(vararg entries: Pair<String, List<ByteArray>>): ByteArray {
        val presentCodes = entries.map { it.first }.toSet()
        val defaults = listOf(
            "ADTRACK" to listOf(domain("ads.example")),
            "ADWILD" to listOf(domain("wild.example")),
            "ADEX" to listOf(domain("good.example")),
            "THREAT" to listOf(domain("bad.example")),
        ).filterNot { it.first in presentCodes }
        return rawArtifact(*(entries.toList() + defaults).toTypedArray())
    }

    private fun rawArtifact(vararg entries: Pair<String, List<ByteArray>>): ByteArray =
        entries.fold(ByteArray(0)) { acc, (code, domains) ->
            acc + lengthField(1, geoSite(code, domains))
        }

    private fun geoSite(code: String, domains: List<ByteArray>): ByteArray {
        var out = lengthField(1, code.encodeToByteArray())
        domains.forEach { out += lengthField(2, it) }
        return out
    }

    private fun domain(value: String): ByteArray = domainBytes(value.encodeToByteArray())

    private fun domainBytes(value: ByteArray): ByteArray =
        byteArrayOf(0x08, 0x02) + lengthField(2, value)

    private fun lengthField(number: Int, payload: ByteArray): ByteArray =
        varint((number shl 3) or 2) + varint(payload.size) + payload

    private fun varint(value: Int): ByteArray {
        var remaining = value
        var out = ByteArray(0)
        while (remaining >= 0x80) {
            out += ((remaining and 0x7f) or 0x80).toByte()
            remaining = remaining ushr 7
        }
        return out + remaining.toByte()
    }
}
