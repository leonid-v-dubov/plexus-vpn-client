package ing.plexus.vpn.net

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Credential-free direct-path probe used only while a vkturn session is
 * active. It fetches a small reference set of high-whitelist-probability RU
 * hosts outside the tunnel (every socket is protect()ed) to detect whitelist
 * mode: when even these references stop answering directly, bypass traffic
 * would blackhole and the next vkturn config compile must route it through the
 * tunnel too. Targets are compile-time constants, not user data; diagnostics
 * record outcome kinds and counts only, never host names. */
class DirectRuReachabilityProber(
    private val targets: List<String> = DefaultTargets,
) {
    data class Result(
        val reachable: Boolean,
        val succeededTargets: Int,
        val failedTargets: Int,
    )

    /** One probe round over the reference set sharing a single deadline. The
     * round is reachable when any reference answers — one live direct path is
     * enough evidence that whitelist mode is not fully closed. Target order is
     * shuffled per round: a fixed vk.com→ya.ru→gosuslugi sequence repeating on
     * a fixed cadence is exactly the behavioral rhythm DPI correlation looks
     * for, while any single shuffled handshake stays indistinguishable from
     * ordinary mass-market traffic. */
    fun probe(timeoutMs: Long, protectSocket: (Socket) -> Boolean): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var succeeded = 0
        var failed = 0
        for (target in targets.shuffled()) {
            val remaining = remainingMs(deadline)
            if (remaining <= 0) {
                failed += targets.size - succeeded - failed
                break
            }
            if (fetch(target, remaining, deadline, protectSocket)) succeeded++ else failed++
        }
        return Result(succeeded > 0, succeeded, failed)
    }

    private fun fetch(
        host: String,
        budgetMs: Long,
        deadline: Long,
        protectSocket: (Socket) -> Boolean,
    ): Boolean {
        var raw: Socket? = null
        var tls: SSLSocket? = null
        return try {
            val socket = Socket()
            raw = socket
            if (!protectTcpSocketBeforeConnect(socket, protectSocket)) return false
            val stepMs = (budgetMs / 2).coerceIn(1, StepTimeoutCapMs).toInt()
            socket.connect(InetSocketAddress(host, HttpsPort), stepMs)
            socket.soTimeout = stepMs
            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, HttpsPort, true) as SSLSocket
            tls = secure
            secure.soTimeout = remainingMs(deadline).coerceIn(1, StepTimeoutCapMs).toInt()
            val parameters = secure.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            secure.sslParameters = parameters
            secure.startHandshake()
            val request = "GET / HTTP/1.1\r\n" +
                "Host: $host\r\n" +
                "User-Agent: plexus-vpn-android/0.1\r\n" +
                "Accept: */*\r\n" +
                "Accept-Encoding: identity\r\n" +
                "Connection: close\r\n\r\n"
            secure.outputStream.write(request.encodeToByteArray())
            secure.outputStream.flush()
            // Any real response bytes past the handshake prove the direct path
            // carries TLS traffic, not just an open TCP port.
            secure.inputStream.read() >= 0
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    private fun remainingMs(deadline: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())

    companion object {
        private const val HttpsPort = 443
        private const val StepTimeoutCapMs = 4_000L

        /** Reference set: `vk.com` because VK infrastructure is whitelisted by
         * construction (it is what the vkturn transport itself rides),
         * `ya.ru` as Yandex's canonical connectivity endpoint and
         * `www.gosuslugi.ru` as the state portal — the highest-probability
         * members of any whitelist regime. All three dead means the direct RU
         * path is effectively gone, not merely deprioritized. */
        val DefaultTargets = listOf("vk.com", "ya.ru", "www.gosuslugi.ru")
    }
}
