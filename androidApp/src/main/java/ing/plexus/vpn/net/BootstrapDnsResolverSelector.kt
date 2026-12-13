package ing.plexus.vpn.net

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/** Probe-driven bootstrap resolver selection. The xray engine's own resolver
 * dials directly (protected sockets, outside the tunnel), so a resolver that
 * the local network filters breaks hostname resolution fleet-wide even before
 * any censorship circumvention can start. Rather than hardcoding one operator,
 * the selector races a small pool of diverse anycast resolvers and picks the
 * preferred one that actually answers on this network. Probing is a plain
 * DNS wire query — indistinguishable from resolution traffic the OS itself
 * produces constantly. */
class BootstrapDnsResolverSelector(
    private val candidates: List<String> = DefaultCandidates,
    private val random: SecureRandom = SecureRandom(),
) {

    /** Races all candidates with real DNS wire queries sharing one deadline
     * and returns the highest-priority responder, or null when the network
     * filters every candidate (callers then keep the historical default —
     * selection must never make connectivity worse than the hardcoded past). */
    fun select(timeoutMs: Long, protectSocket: (Socket) -> Boolean, protectDatagram: (DatagramSocket) -> Boolean): String? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val responsive = mutableSetOf<String>()
        val threads = candidates.map { candidate ->
            Thread {
                if (probe(candidate, deadline, protectSocket, protectDatagram)) {
                    synchronized(responsive) { responsive += candidate }
                }
            }.apply { isDaemon = true; start() }
        }
        val joinBudget = timeoutMs / candidates.size.coerceAtLeast(1)
        for (thread in threads) {
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) break
            thread.join(remaining.coerceAtMost(joinBudget).coerceAtLeast(50L))
        }
        return candidates.firstOrNull { it in responsive }
    }

    /** One candidate, one query, UDP first with a TCP fallback: some networks
     * filter UDP/53 while passing TCP/53. A correct rcode for the constant
     * probe name is the only success signal — anything else is filtering or
     * a captive middlebox answer we do not want to build on. */
    private fun probe(
        candidate: String,
        deadlineNanos: Long,
        protectSocket: (Socket) -> Boolean,
        protectDatagram: (DatagramSocket) -> Boolean,
    ): Boolean {
        if (probeUdp(candidate, deadlineNanos, protectDatagram)) return true
        return probeTcp(candidate, deadlineNanos, protectSocket)
    }

    private fun probeUdp(candidate: String, deadlineNanos: Long, protectDatagram: (DatagramSocket) -> Boolean): Boolean {
        var socket: DatagramSocket? = null
        return try {
            val id = random.nextInt(0x10000)
            val query = buildQuery(id)
            val ds = DatagramSocket()
            socket = ds
            // Bind before protecting so the fd exists — same dance as TCP,
            // Android's protect works on the live descriptor.
            ds.bind(null)
            if (!protectDatagram(ds)) return false
            val budget = ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceIn(1, StepCapMs).toInt()
            ds.soTimeout = budget
            val address = InetAddress.getByName(candidate)
            ds.send(DatagramPacket(query, query.size, InetSocketAddress(address, DnsPort)))
            val buffer = ByteArray(512)
            val response = DatagramPacket(buffer, buffer.size)
            ds.receive(response)
            validateResponse(buffer, response.length, id)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun probeTcp(candidate: String, deadlineNanos: Long, protectSocket: (Socket) -> Boolean): Boolean {
        var socket: Socket? = null
        return try {
            val id = random.nextInt(0x10000)
            val query = buildQuery(id)
            val s = Socket()
            socket = s
            if (!protectTcpSocketBeforeConnect(s, protectSocket)) return false
            val budget = ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceIn(1, StepCapMs).toInt()
            s.connect(InetSocketAddress(candidate, DnsPort), budget)
            s.soTimeout = budget
            val framed = byteArrayOf((query.size shr 8).toByte(), query.size.toByte()) + query
            s.outputStream.write(framed)
            s.outputStream.flush()
            val input = s.inputStream
            val lenHi = input.read()
            val lenLo = input.read()
            if (lenHi < 0 || lenLo < 0) return false
            val length = (lenHi shl 8) or lenLo
            if (length <= 0 || length > 2048) return false
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(buffer, read, length - read)
                if (n < 0) return false
                read += n
            }
            validateResponse(buffer, length, id)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { socket?.close() }
        }
    }

    /** Minimal wire-format query: random id, RD flag, single A question for
     * the constant probe name. Hand-rolled rather than a library because the
     * client deliberately ships no DNS dependency. */
    internal fun buildQuery(id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xff)
        out.write(0x01); out.write(0x00) // RD
        out.write(0x00); out.write(0x01) // QDCOUNT=1
        out.write(0x00); out.write(0x00) // ANCOUNT
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        for (label in ProbeName.split('.')) {
            out.write(label.length)
            label.encodeToByteArray().forEach { out.write(it.toInt()) }
        }
        out.write(0x00) // root terminator
        out.write(0x00); out.write(0x01) // QTYPE=A
        out.write(0x00); out.write(0x01) // QCLASS=IN
        return out.toByteArray()
    }

    internal fun validateResponse(buffer: ByteArray, length: Int, id: Int): Boolean {
        if (length < 12) return false
        val responseId = ((buffer[0].toInt() and 0xff) shl 8) or (buffer[1].toInt() and 0xff)
        if (responseId != id) return false
        val flags = buffer[2].toInt() and 0xff
        if (flags and 0x80 == 0) return false // QR must be set
        val rcode = buffer[3].toInt() and 0x0f
        return rcode == 0 || rcode == 3 // NOERROR or NXDOMAIN both prove a live resolver path
    }

    companion object {
        private const val DnsPort = 53
        private const val StepCapMs = 1_500L

        /** Constant probe target: a short, globally present name every
         * recursive resolver answers or negatively answers deterministically.
         * NXDOMAIN still proves reachability — the point is the wire path,
         * not the content. */
        private const val ProbeName = "cloudflare.com"

        /** Diverse-operator anycast pool in preference order: Cloudflare
         * (historical default), Google, Quad9. Filtering pressure rarely hits
         * all three operators at once outside full-whitelist regimes — and in
         * those, bootstrap DNS is moot because resolution rides the tunnel. */
        val DefaultCandidates = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
    }
}
