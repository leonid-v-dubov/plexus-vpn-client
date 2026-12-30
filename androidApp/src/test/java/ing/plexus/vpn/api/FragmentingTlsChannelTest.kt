package ing.plexus.vpn.api

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Wire-level tests for the fragmenting TLS channel. The full handshake round
 * trip against a validating chain is exercised by the live-environment probe
 * (loopback certificate plumbing adds no evidence beyond what the JDK TLS
 * stack already guarantees); these tests pin the two properties that make the
 * channel what it is: first-flight segmentation and fail-closed behavior. */
class FragmentingTlsChannelTest {

    @Test
    fun handshakeNeverCompletesAgainstNonTlsPeer() {
        // Fail-closed guard: the channel must not silently succeed when the
        // peer is garbage. A weakening regression (disabled validation, fake
        // handshake state) would turn this green while stripping the security
        // property the transport contract requires.
        val listener = ServerSocket(0)
        val port = listener.localPort
        thread(isDaemon = true) {
            try {
                listener.accept().close()
            } catch (_: Exception) {
            }
        }
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
        socket.soTimeout = 3000
        val channel = FragmentingTlsChannel(socket, "localhost", port)
        try {
            channel.handshake(2500)
            fail("handshake against a non-TLS peer must not complete")
        } catch (_: Exception) {
            // expected — EOF or SSL failure
        }
    }

    @Test
    fun firstFlightIsFragmentedOnTheWire() {
        // A raw capture server reads everything and closes. Loopback preserves
        // small-write boundaries closely enough when writes are spaced by the
        // fragment delay: one coalesced blob means fragmentation regressed.
        val listener = ServerSocket(0)
        val port = listener.localPort
        val readTiming = mutableListOf<Pair<Long, Int>>()
        thread(isDaemon = true) {
            try {
                val accepted = listener.accept()
                accepted.soTimeout = 2500
                val input = accepted.inputStream
                val buf = ByteArray(65535)
                var total = 0
                while (total < 100) {
                    val n = input.read(buf)
                    if (n < 0) break
                    readTiming.add(System.nanoTime() to n)
                    total += n
                }
            } catch (_: Exception) {
            }
        }
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
        socket.soTimeout = 3000
        val channel = FragmentingTlsChannel(socket, "localhost", port,
            fragmentBytes = 40, fragmentDelayMs = 8)
        try {
            channel.handshake(1500)
        } catch (_: Exception) {
            // no TLS peer — the handshake cannot complete, irrelevant here
        }
        Thread.sleep(400)
        val sizes = readTiming.map { it.second }
        assertTrue(
            "first flight must arrive in several reads, got sizes=$sizes",
            sizes.size >= 3,
        )
        assertTrue(
            "individual reads must be small (fragment-sized), got sizes=$sizes",
            sizes.take(3).all { it <= 120 },
        )
    }
}
