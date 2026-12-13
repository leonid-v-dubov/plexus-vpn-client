package ing.plexus.vpn.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapDnsResolverSelectorTest {

    private val selector = BootstrapDnsResolverSelector()

    @Test
    fun `query carries the random id and a single A question`() {
        val query = selector.buildQuery(0xBEEF)

        assertEquals(0xBE.toInt(), query[0].toInt() and 0xff)
        assertEquals(0xEF.toInt(), query[1].toInt() and 0xff)
        // RD flag set, QDCOUNT=1, everything else zero in the header.
        assertEquals(0x01, query[2].toInt() and 0xff)
        assertEquals(0, query[3].toInt())
        assertEquals(1, query[5].toInt())
        assertEquals(0, query[7].toInt())
        // Question wire shape: labels of cloudflare.com, root terminator, A/IN.
        val expectedTail = byteArrayOf(
            10, *"cloudflare".encodeToByteArray(),
            3, *"com".encodeToByteArray(),
            0, 0, 1, 0, 1,
        )
        assertArrayEquals(expectedTail, query.copyOfRange(12, query.size))
    }

    @Test
    fun `response validation requires the matching id and QR bit`() {
        val query = selector.buildQuery(0x1234)
        // Minimal valid response header: same id, QR set, noerror.
        val good = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(),
            0, 1, 0, 1, 0, 0, 0, 0,
        )
        assertTrue(selector.validateResponse(good, good.size, 0x1234))

        // Wrong id never validates — that is the spoof filter.
        assertFalse(selector.validateResponse(good, good.size, 0x5678))

        // A query-shaped packet (QR unset) is not a response.
        val notResponse = good.copyOf()
        notResponse[2] = 0x01
        assertFalse(selector.validateResponse(notResponse, notResponse.size, 0x1234))

        // Truncated garbage never validates.
        assertFalse(selector.validateResponse(good, 5, 0x1234))

        // NXDOMAIN still proves a live resolver path.
        val nxdomain = good.copyOf()
        nxdomain[3] = 0x83.toByte()
        assertTrue(selector.validateResponse(nxdomain, nxdomain.size, 0x1234))

        // SERVFAIL does not — the path is present but broken.
        val servfail = good.copyOf()
        servfail[3] = 0x82.toByte()
        assertFalse(selector.validateResponse(servfail, servfail.size, 0x1234))
    }

    @Test
    fun `candidate pool keeps the diverse-operator preference order`() {
        assertEquals(listOf("1.1.1.1", "8.8.8.8", "9.9.9.9"), BootstrapDnsResolverSelector.DefaultCandidates)
    }
}
