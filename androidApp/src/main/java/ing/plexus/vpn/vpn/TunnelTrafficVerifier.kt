package ing.plexus.vpn.vpn

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Real verification through the established tunnel. Only status, outcome
 * classes and latency are exposed; response bodies and endpoints are never
 * logged. HTTPS proves the TCP plane while the DNS canary proves the separate
 * resolution plane applications depend on. */
class TunnelTrafficVerifier(
    private val dnsProbe: (String, Long) -> InTunnelDnsCanary.Result = { server, timeoutMs ->
        InTunnelDnsCanary().probe(server, timeoutMs)
    },
    private val probeUrls: List<String> = ProbeUrls,
) {
    enum class FailureLayer {
        Dns,
        Tcp,
    }

    data class Result(
        val success: Boolean,
        val latencyMs: Long? = null,
        val httpStatus: Int? = null,
        val dnsLatencyMs: Long? = null,
        val dnsOutcome: InTunnelDnsCanary.Outcome? = null,
        val failureLayer: FailureLayer? = null,
    )

    fun verify(totalTimeoutMs: Long, attempts: Int = 2, dnsServer: String? = null): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs)
        repeat(attempts.coerceAtLeast(1)) { index ->
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) return Result(false)
            val result = verifyOnce(remainingMs, dnsServer)
            if (result.success) return result
            if (index + 1 < attempts) {
                val pause = minOf(700L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0L))
                if (pause > 0) Thread.sleep(pause)
            }
        }
        return Result(false)
    }

    /** Failure is counted only when every target is unreachable: a tunnel
     * reconnect cannot fix an unreachable destination, so single-target
     * probing would tear down healthy tunnels during a target-side incident
     * and make the whole fleet failover in lockstep. In the healthy case only
     * the first target is probed, so steady-state probe traffic is unchanged.
     * DNS is checked first because it is the cheaper plane-specific signal;
     * its budget is capped so a dead resolver path cannot starve the TCP
     * evidence inside the same total deadline. */
    fun verifyOnce(timeoutMs: Long, dnsServer: String? = null): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var dnsLatencyMs: Long? = null
        var dnsOutcome: InTunnelDnsCanary.Outcome? = null
        if (!dnsServer.isNullOrBlank()) {
            val dns = dnsProbe(dnsServer, dnsProbeBudgetMs(timeoutMs))
            dnsLatencyMs = dns.latencyMs
            dnsOutcome = dns.outcome
            if (!dns.success) {
                return Result(
                    success = false,
                    dnsLatencyMs = dnsLatencyMs,
                    dnsOutcome = dnsOutcome,
                    failureLayer = FailureLayer.Dns,
                )
            }
        }

        for ((index, url) in probeUrls.withIndex()) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) break
            // Every target gets a guaranteed fair share of the budget: without
            // the cap a primary that accepts TCP and then stalls (middlebox-style
            // blackhole) could eat the whole budget and the failure would again
            // be counted on single-target evidence — exactly what this guards against.
            val shareMs = remainingMs / (probeUrls.size - index)
            val result = probeOnce(url, shareMs)
            if (result.success) {
                return result.copy(dnsLatencyMs = dnsLatencyMs, dnsOutcome = dnsOutcome)
            }
        }
        return Result(
            success = false,
            dnsLatencyMs = dnsLatencyMs,
            dnsOutcome = dnsOutcome,
            failureLayer = FailureLayer.Tcp,
        )
    }

    /** Passive user traffic already proves the TCP/data plane, but it does not
     * prove that new names can still resolve. The canary therefore remains
     * independent of passive liveness instead of being suppressed by it. */
    fun verifyDnsOnly(dnsServer: String, timeoutMs: Long): Result {
        val dns = dnsProbe(dnsServer, timeoutMs.coerceIn(1L, InTunnelDnsCanary.MaxProbeTimeoutMs))
        return Result(
            success = dns.success,
            latencyMs = dns.latencyMs,
            dnsLatencyMs = dns.latencyMs,
            dnsOutcome = dns.outcome,
            failureLayer = if (dns.success) null else FailureLayer.Dns,
        )
    }

    private fun dnsProbeBudgetMs(timeoutMs: Long): Long =
        minOf(InTunnelDnsCanary.MaxProbeTimeoutMs, (timeoutMs / 2).coerceAtLeast(1L))

    private fun probeOnce(url: String, timeoutMs: Long): Result {
        val started = System.nanoTime()
        return runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = minOf(3_000L, timeoutMs).toInt().coerceAtLeast(1)
            connection.readTimeout = minOf(4_000L, timeoutMs).toInt().coerceAtLeast(1)
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "plexus-vpn-android/0.1")
            try {
                val status = connection.responseCode
                val latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                Result(status in 200..399, latency, status)
            } finally {
                connection.disconnect()
            }
        }.getOrElse { Result(false) }
    }

    companion object {
        // Independent failure domains. Both endpoints are the standard
        // connectivity probes major platforms already use, so this traffic is
        // indistinguishable from ordinary system noise; probe results expose
        // only status/latency and bodies are never read or logged.
        private val ProbeUrls = listOf(
            "https://www.cloudflare.com/cdn-cgi/trace",
            "https://connectivitycheck.gstatic.com/generate_204",
        )
    }
}
