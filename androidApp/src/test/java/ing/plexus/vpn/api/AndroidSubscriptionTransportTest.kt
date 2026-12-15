package ing.plexus.vpn.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class AndroidSubscriptionTransportTest {

    @Test
    fun `bounded read returns a small document completely`() {
        val body = "vless://a vless://b".encodeToByteArray()

        val read = readBoundedBody(ByteArrayInputStream(body), 1024, Long.MAX_VALUE)

        assertArrayEquals(body, read)
    }

    @Test
    fun `bounded read assembles a document spanning many chunks`() {
        val body = ByteArray(100_000) { (it % 251).toByte() }

        val read = readBoundedBody(ByteArrayInputStream(body), 1024 * 1024, Long.MAX_VALUE)

        assertEquals(body.size, read.size)
        assertArrayEquals(body, read)
    }

    @Test
    fun `bounded read rejects a document exceeding the cap`() {
        val body = ByteArray(2048) { 1 }

        assertThrows(IOException::class.java) {
            readBoundedBody(ByteArrayInputStream(body), 1024, Long.MAX_VALUE)
        }
    }

    @Test
    fun `bounded read accepts a document exactly at the cap`() {
        val body = ByteArray(1024) { 1 }

        val read = readBoundedBody(ByteArrayInputStream(body), 1024, Long.MAX_VALUE)

        assertEquals(1024, read.size)
    }

    @Test
    fun `bounded read fails a slow drip after the deadline`() {
        // one byte per read, endlessly — the shape of a slow-drip response that
        // per-read socket timeouts alone cannot bound
        val drip = object : InputStream() {
            override fun read(): Int = 1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                buffer[offset] = 1
                return 1
            }
        }

        assertThrows(IOException::class.java) {
            readBoundedBody(drip, Int.MAX_VALUE, System.currentTimeMillis() + 50)
        }
    }
}
