package ing.plexus.vpn.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** Throughput measurement through whatever path the device currently routes —
 *  with the tunnel up that is the honest end-to-end speed of the connection.
 *  The payload comes from Cloudflare's anycast speed-test endpoint: it exists
 *  exactly for this, needs no auth and never touches our own servers, so the
 *  measurement burns only the user's tunnel quota, never the fleet's bandwidth
 *  beyond the encrypted transport itself. No endpoint credentials, tokens or
 *  server names are involved or logged. */
object TunnelSpeedTester {

    data class Result(
        val bytes: Long,
        val elapsedMs: Long,
    ) {
        val mbps: Double get() = if (elapsedMs <= 0) 0.0 else bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0
    }

    class MeasurementException(message: String) : Exception(message)

    suspend fun measure(sizeBytes: Long, onProgress: (Float) -> Unit): Result = withContext(Dispatchers.IO) {
        val url = URL("https://speed.cloudflare.com/__down?bytes=$sizeBytes")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            useCaches = false
            setRequestProperty("User-Agent", "plexus-vpn-speedtest")
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw MeasurementException("http ${connection.responseCode}")
            }
            val startedAt = System.nanoTime()
            var firstByteAt = 0L
            var total = 0L
            val buffer = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                while (coroutineContext.isActive) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (firstByteAt == 0L) firstByteAt = System.nanoTime()
                    total += read
                    onProgress((total.toDouble() / sizeBytes.toDouble()).toFloat().coerceAtMost(1f))
                }
            }
            if (!coroutineContext.isActive) throw MeasurementException("cancelled")
            if (total < sizeBytes / 2) throw MeasurementException("truncated")
            val elapsedNanos = System.nanoTime() - (if (firstByteAt > 0) firstByteAt else startedAt)
            Result(bytes = total, elapsedMs = elapsedNanos / 1_000_000)
        } finally {
            connection.disconnect()
        }
    }
}
