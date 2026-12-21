package ing.plexus.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class InTunnelDnsCanaryTest {

    @Test
    fun `probe names are cache-busting random subdomains of the probe zone`() {
        val canary = InTunnelDnsCanary()
        val names = (1..5).map { canary.probeName() }.toSet()

        assertTrue(names.size > 1)
        names.forEach { name ->
            assertTrue(Regex("[0-9a-f]{8}\\.probe\\.plexus\\.ing").matches(name))
        }
    }

    @Test
    fun `nxdomain response proves the dns path`() {
        withUdpResponder(respond = true, rcode = 3) {
            val result = InTunnelDnsCanary(port = it).probe("127.0.0.1", 300)

            assertTrue(result.success)
            assertEquals(InTunnelDnsCanary.Outcome.Success, result.outcome)
            assertTrue((result.latencyMs ?: Long.MAX_VALUE) < 300)
        }
    }

    @Test
    fun `mismatched response id is not liveness evidence`() {
        withUdpResponder(respond = true, rcode = 0, rewriteId = true) {
            val result = InTunnelDnsCanary(port = it).probe("127.0.0.1", 300)

            assertFalse(result.success)
            assertEquals(InTunnelDnsCanary.Outcome.InvalidResponse, result.outcome)
        }
    }

    @Test
    fun `silent resolver is bounded by the probe timeout`() {
        val blackhole = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        try {
            val started = System.nanoTime()
            val result = InTunnelDnsCanary(port = blackhole.localPort).probe("127.0.0.1", 60)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

            assertFalse(result.success)
            assertEquals(InTunnelDnsCanary.Outcome.Timeout, result.outcome)
            assertTrue("probe exceeded its bounded wait: ${elapsedMs}ms", elapsedMs < 500)
        } finally {
            blackhole.close()
        }
    }

    private fun withUdpResponder(
        respond: Boolean,
        rcode: Int,
        rewriteId: Boolean = false,
        block: (Int) -> Unit,
    ) {
        val server = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            try {
                val buffer = ByteArray(2_048)
                val packet = DatagramPacket(buffer, buffer.size)
                server.receive(packet)
                if (respond) {
                    val response = buffer.copyOf(packet.length)
                    response[0] = if (rewriteId) (response[0].toInt() xor 0xff).toByte() else response[0]
                    response[2] = 0x81.toByte()
                    response[3] = (0x80 or rcode).toByte()
                    server.send(DatagramPacket(response, response.size, packet.socketAddress))
                }
            } catch (_: Throwable) {
                // The test closing the socket is the normal shutdown path.
            }
        }
        thread.isDaemon = true
        thread.start()
        try {
            block(server.localPort)
        } finally {
            server.close()
            thread.join(1_000)
        }
    }
}
