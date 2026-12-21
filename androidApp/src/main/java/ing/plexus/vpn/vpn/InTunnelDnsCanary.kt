package ing.plexus.vpn.vpn

import ing.plexus.vpn.net.DnsWireCodec
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** Cache-independent DNS wire probe into the VPN interface. The socket is
 * deliberately never passed to VpnService.protect(): entering the tun is the
 * whole point, because the probe must measure the interception/forwarding path
 * applications depend on rather than the physical network. */
class InTunnelDnsCanary(
    private val random: SecureRandom = SecureRandom(),
    private val port: Int = DnsPort,
) {
    enum class Outcome {
        Success,
        Timeout,
        InvalidResponse,
        IoError,
    }

    data class Result(
        val success: Boolean,
        val outcome: Outcome,
        val latencyMs: Long? = null,
    )

    fun probe(server: String, timeoutMs: Long): Result {
        val started = System.nanoTime()
        var socket: DatagramSocket? = null
        return try {
            val id = random.nextInt(0x10000)
            val qname = probeName()
            val query = DnsWireCodec.buildQuery(id, qname)
            val ds = DatagramSocket()
            socket = ds
            ds.soTimeout = timeoutMs.coerceIn(1L, MaxProbeTimeoutMs).toInt()
            val address = InetAddress.getByName(server)
            ds.connect(InetSocketAddress(address, port))
            ds.send(DatagramPacket(query, query.size, address, port))
            val buffer = ByteArray(ResponseBufferBytes)
            val response = DatagramPacket(buffer, buffer.size)
            ds.receive(response)
            val latency = elapsedMs(started)
            if (DnsWireCodec.validateResponse(buffer, response.length, id)) {
                Result(true, Outcome.Success, latency)
            } else {
                Result(false, Outcome.InvalidResponse, latency)
            }
        } catch (_: SocketTimeoutException) {
            Result(false, Outcome.Timeout, elapsedMs(started))
        } catch (_: Throwable) {
            Result(false, Outcome.IoError, elapsedMs(started))
        } finally {
            runCatching { socket?.close() }
        }
    }

    internal fun probeName(): String {
        val entropy = ByteArray(4)
        random.nextBytes(entropy)
        val label = entropy.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return "$label.$ProbeZone"
    }

    private fun elapsedMs(started: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

    companion object {
        private const val DnsPort = 53
        private const val ResponseBufferBytes = 2_048
        private const val ProbeZone = "probe.plexus.ing"
        const val MaxProbeTimeoutMs = 1_200L
    }
}
