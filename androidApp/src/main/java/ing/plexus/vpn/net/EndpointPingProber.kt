package ing.plexus.vpn.net

import ing.plexus.vpn.core.domain.Endpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Entry round-trip measurement. A completed blocking `Socket.connect` costs
 * exactly one kernel-level TCP handshake, so its wall time is the honest RTT
 * to the endpoint entry — unlike the health probes, whose durations include
 * the TLS handshake and tens of kilobytes of body transfer and therefore track
 * throughput, not latency. The socket is protected outside the tunnel when one
 * is active, because a probe routed back through the VPN would measure the
 * tunnel loop instead of the direct entry path.
 *
 * The minimum across samples is reported: RTT is a floor property, so the
 * least-queued sample is the accurate one and it also discards the first-sample
 * DNS resolution cost once the OS cache is warm. */
class EndpointPingProber(
    private val protectorProvider: () -> ((Socket) -> Boolean)? = { ing.plexus.vpn.vpn.PlexusVpnService.socketProtector },
) {
    suspend fun probe(endpoint: Endpoint, samples: Int = DefaultSamples, timeoutMs: Long = SampleTimeoutMs): Long? =
        withContext(Dispatchers.IO) {
            if (endpoint.server.isBlank() || endpoint.port !in 1..65535) return@withContext null
            val rtts = ArrayList<Long>(samples)
            repeat(samples.coerceAtLeast(1)) { index ->
                if (index > 0) delay(InterSampleGapMs)
                measureOnce(endpoint, timeoutMs)?.let(rtts::add)
            }
            rtts.minOrNull()
        }

    private fun measureOnce(endpoint: Endpoint, timeoutMs: Long): Long? {
        var socket: Socket? = null
        return try {
            val raw = Socket()
            socket = raw
            protectorProvider()?.let { protect -> protectTcpSocketBeforeConnect(raw, protect) }
            val started = System.nanoTime()
            raw.connect(InetSocketAddress(endpoint.server, endpoint.port), timeoutMs.toInt())
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started).coerceAtLeast(1)
        } catch (error: Throwable) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    companion object {
        const val DefaultSamples = 3
        const val SampleTimeoutMs = 2_000L
        private const val InterSampleGapMs = 75L
    }
}
