package ing.plexus.vpn.net

import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.control.ConnectFailureClassifier
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.TransportProtocol
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Credential-free reachability probe for a primary REALITY/TLS transport.
 * It follows the endpoint's public decoy far enough to prove that a TLS-shaped
 * stream can move real bytes, not merely accept TCP. The probe never receives
 * the endpoint UUID and therefore cannot authenticate as the user; it is a
 * recovery hint whose result is still verified by a full tunnel connect. */
class PrimaryTransportProber {
    data class Result(
        val success: Boolean,
        val failureClass: ConnectFailureClass? = null,
        val latencyMs: Long? = null,
    )

    fun probe(endpoint: Endpoint, timeoutMs: Long, protectSocket: (Socket) -> Boolean): Result {
        if (endpoint.protocol != TransportProtocol.VlessReality && endpoint.protocol != TransportProtocol.VlessTls) {
            return Result(false, ConnectFailureClass.ConfigInvalid)
        }
        if (endpoint.server.isBlank() || endpoint.port !in 1..65535) {
            return Result(false, ConnectFailureClass.ConfigInvalid)
        }
        val started = System.nanoTime()
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val host = endpoint.sni?.takeIf { it.isNotBlank() } ?: endpoint.server
        var raw: Socket? = null
        var tls: SSLSocket? = null
        return try {
            val socket = Socket()
            raw = socket
            if (!protectTcpSocketBeforeConnect(socket, protectSocket)) return Result(false, ConnectFailureClass.VpnInterface)
            socket.connect(
                InetSocketAddress(endpoint.server, endpoint.port),
                remainingMs(deadline).coerceIn(1, ConnectTimeoutCapMs).toInt(),
            )
            socket.soTimeout = remainingMs(deadline).coerceIn(1, ReadTimeoutCapMs).toInt()
            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, endpoint.port, true) as SSLSocket
            tls = secure
            secure.soTimeout = remainingMs(deadline).coerceIn(1, ReadTimeoutCapMs).toInt()
            val parameters = secure.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            secure.sslParameters = parameters
            secure.startHandshake()

            val plan = probePlan(host)
            val request = "GET ${plan.path} HTTP/1.1\r\n" +
                "Host: $host\r\n" +
                "User-Agent: plexus-vpn-android/0.1\r\n" +
                "Accept: */*\r\n" +
                "Accept-Encoding: identity\r\n" +
                "Connection: close\r\n\r\n"
            secure.outputStream.write(request.encodeToByteArray())
            secure.outputStream.flush()
            val buffer = ByteArray(8192)
            var bytes = 0
            while (bytes < plan.requiredBytes && remainingMs(deadline) > 0) {
                val read = runCatching { secure.inputStream.read(buffer) }.getOrElse { -1 }
                if (read <= 0) break
                bytes += read
            }
            val latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            if (bytes >= plan.requiredBytes) {
                Result(true, latencyMs = latency)
            } else {
                Result(false, ConnectFailureClass.ConnectTimeout, latency)
            }
        } catch (error: Throwable) {
            Result(false, classify(error), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
        } finally {
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    private fun classify(error: Throwable): ConnectFailureClass {
        val classified = ConnectFailureClassifier.classifyMessage(error.message)
        if (classified != ConnectFailureClass.Unknown) return classified
        return if (error is SocketTimeoutException) ConnectFailureClass.ConnectTimeout else ConnectFailureClass.Unknown
    }

    private fun remainingMs(deadline: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1)

    private data class ProbePlan(val path: String, val requiredBytes: Int)

    private fun probePlan(host: String): ProbePlan = when (host.lowercase()) {
        "dl.google.com" -> ProbePlan("/android/repository/repository2-1.xml", RequiredProbeBytes)
        "mirror.hetzner.de" -> ProbePlan(
            "/debian/packages/dists/stable/main/binary-amd64/Packages.gz",
            RequiredProbeBytes,
        )
        else -> ProbePlan("/", RequiredProbeBytes)
    }

    companion object {
        private const val ConnectTimeoutCapMs = 2_500L
        private const val ReadTimeoutCapMs = 4_000L
        private const val RequiredProbeBytes = 20 * 1024
    }
}
