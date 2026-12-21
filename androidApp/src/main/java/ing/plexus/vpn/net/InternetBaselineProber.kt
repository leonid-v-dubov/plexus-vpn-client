package ing.plexus.vpn.net

import android.os.SystemClock
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Coarse answer to "did the underlying network itself carry Internet traffic
 *  at failure time". The states deliberately do not identify probe targets. */
enum class InternetBaselineState {
    Global,
    RuOnly,
    None,
    Unknown,
}

internal enum class BaselineGroupOutcome {
    Success,
    Failure,
    Unknown,
}

/** Credential-free HTTPS control probes outside the VPN tunnel. ICMP is not a
 *  useful Android/user-space Internet signal, so every probe performs a real
 *  TLS handshake and expects response bytes. Host names are compile-time
 *  constants and never enter diagnostics or telemetry; only the coarse state
 *  may leave the device in opted-in availability reports. */
class InternetBaselineProber(
    private val globalTargets: List<String> = DefaultGlobalTargets,
    private val ruTargets: List<String> = DirectRuReachabilityProber.DefaultTargets,
) {
    data class DetailedResult(
        val state: InternetBaselineState,
        /** Awake-time latency of the successful global reference. RU-only
         *  fallback latency is deliberately not exposed: it is not comparable
         *  to the global connectivity probes used inside the tunnel. */
        val globalLatencyMs: Long?,
    )

    /** Probes just enough of the reference sets to classify the direct path.
     *  A live global reference is decisive, so RU references are not needed in
     *  that case; otherwise RU whitelist references distinguish a fully dead
     *  network from a whitelist/censored one. */
    fun probe(timeoutMs: Long, protectSocket: (Socket) -> Boolean): InternetBaselineState =
        probeDetailed(timeoutMs, protectSocket = protectSocket).state

    /** Same bounded classification round, additionally exposing the global
     *  reference latency for local quality attribution. The value never enters
     *  availability telemetry; diagnostics may carry only the numeric latency. */
    fun probeDetailed(
        timeoutMs: Long,
        preferredGlobalTarget: String? = null,
        protectSocket: (Socket) -> Boolean,
    ): DetailedResult {
        // Each reference group gets its own budget. Sharing one deadline would
        // make a fully dead network unclassifiable: slow global timeouts would
        // consume the whole round before the whitelist references even ran.
        val global = probeGroup(globalTargets, freshDeadline(timeoutMs), protectSocket, preferredGlobalTarget)
        if (global.outcome == BaselineGroupOutcome.Success) {
            return DetailedResult(InternetBaselineState.Global, global.latencyMs)
        }
        val ru = probeGroup(ruTargets, freshDeadline(timeoutMs), protectSocket)
        return DetailedResult(classify(global.outcome, ru.outcome), globalLatencyMs = null)
    }

    private data class GroupResult(
        val outcome: BaselineGroupOutcome,
        val latencyMs: Long?,
    )

    private data class TargetResult(
        val outcome: TargetOutcome,
        val latencyMs: Long? = null,
    )

    private fun probeGroup(
        targets: List<String>,
        deadline: Long,
        protectSocket: (Socket) -> Boolean,
        preferredTarget: String? = null,
    ): GroupResult {
        var failures = 0
        var unknown = 0
        val orderedTargets = if (preferredTarget != null && preferredTarget in targets) {
            listOf(preferredTarget) + (targets - preferredTarget).shuffled()
        } else {
            targets.shuffled()
        }
        for (target in orderedTargets) {
            val remaining = remainingMs(deadline)
            if (remaining <= 0) {
                unknown++
                continue
            }
            val result = fetch(target, remaining, deadline, protectSocket)
            when (result.outcome) {
                TargetOutcome.Success -> return GroupResult(BaselineGroupOutcome.Success, result.latencyMs)
                TargetOutcome.Failure -> failures++
                TargetOutcome.Unknown -> unknown++
            }
        }
        // Unknown dominates when sockets could not even be excluded from the
        // VPN: such a round measured nothing about the underlying network.
        val outcome = when {
            failures > 0 && unknown == 0 -> BaselineGroupOutcome.Failure
            failures >= 2 -> BaselineGroupOutcome.Failure
            else -> BaselineGroupOutcome.Unknown
        }
        return GroupResult(outcome, latencyMs = null)
    }

    private enum class TargetOutcome {
        Success,
        Failure,
        Unknown,
    }

    private fun fetch(
        host: String,
        budgetMs: Long,
        deadline: Long,
        protectSocket: (Socket) -> Boolean,
    ): TargetResult {
        var raw: Socket? = null
        var tls: SSLSocket? = null
        val started = SystemClock.uptimeMillis()
        return try {
            val socket = Socket()
            raw = socket
            if (!protectTcpSocketBeforeConnect(socket, protectSocket)) return TargetResult(TargetOutcome.Unknown)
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
            if (secure.inputStream.read() >= 0) {
                TargetResult(
                    TargetOutcome.Success,
                    (SystemClock.uptimeMillis() - started).coerceAtLeast(1),
                )
            } else {
                TargetResult(TargetOutcome.Failure)
            }
        } catch (_: Throwable) {
            TargetResult(TargetOutcome.Failure)
        } finally {
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    private fun freshDeadline(timeoutMs: Long): Long = SystemClock.uptimeMillis() + timeoutMs

    private fun remainingMs(deadline: Long): Long = deadline - SystemClock.uptimeMillis()

    companion object {
        private const val HttpsPort = 443
        private const val StepTimeoutCapMs = 2_500L

        /** Independent mass-market global references. One success is enough;
         *  the probe never treats a single target outage as a network outage. */
        val CloudflareGlobalTarget = "www.cloudflare.com"
        val DefaultGlobalTargets = listOf(
            CloudflareGlobalTarget,
            "www.google.com",
            "www.microsoft.com",
        )

        internal fun classify(
            global: BaselineGroupOutcome,
            ru: BaselineGroupOutcome,
        ): InternetBaselineState = when {
            global == BaselineGroupOutcome.Success -> InternetBaselineState.Global
            ru == BaselineGroupOutcome.Success -> InternetBaselineState.RuOnly
            global == BaselineGroupOutcome.Failure && ru == BaselineGroupOutcome.Failure -> InternetBaselineState.None
            else -> InternetBaselineState.Unknown
        }
    }
}
