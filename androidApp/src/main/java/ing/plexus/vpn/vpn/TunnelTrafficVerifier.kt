package ing.plexus.vpn.vpn

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Real HTTPS verification through the established tunnel. Only status and
 * latency are exposed; response bodies and endpoints are never logged. */
class TunnelTrafficVerifier {
    data class Result(
        val success: Boolean,
        val latencyMs: Long? = null,
        val httpStatus: Int? = null,
    )

    fun verify(totalTimeoutMs: Long, attempts: Int = 2): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs)
        repeat(attempts.coerceAtLeast(1)) { index ->
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) return Result(false)
            val result = verifyOnce(remainingMs)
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
     * the first target is probed, so steady-state probe traffic is unchanged. */
    fun verifyOnce(timeoutMs: Long): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        for ((index, url) in ProbeUrls.withIndex()) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) break
            // Every target gets a guaranteed fair share of the budget: without
            // the cap a primary that accepts TCP and then stalls (middlebox-style
            // blackhole) could eat the whole budget and the failure would again
            // be counted on single-target evidence — exactly what this guards against.
            val shareMs = remainingMs / (ProbeUrls.size - index)
            val result = probeOnce(url, shareMs)
            if (result.success) return result
        }
        return Result(false)
    }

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
