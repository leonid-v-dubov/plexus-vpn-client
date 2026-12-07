package ing.plexus.vpn.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Throughput measurement through whatever path the device currently routes —
 *  with the tunnel up that is the honest end-to-end speed of the connection.
 *  The payload is a fixed random file on the first-party machine API host family,
 *  so the measurement never depends on Cloudflare or another third-party network.
 *  The edge serves it with no-cache/no-store; the Range request caps smaller
 *  measurements without storing one copy per size. No endpoint credentials,
 *  tokens or server names are involved or logged. */
object TunnelSpeedTester {

    data class Result(
        val bytes: Long,
        val elapsedMs: Long,
    ) {
        val mbps: Double get() = if (elapsedMs <= 0) 0.0 else bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0
    }

    class MeasurementException(message: String) : Exception(message)

    suspend fun measure(sizeBytes: Long, warmupBytes: Long = 0L, onProgress: (Float, Double?) -> Unit): Result = withContext(Dispatchers.IO) {
        var lastFailure: Exception? = null
        for (host in SpeedTestHosts) {
            try {
                return@withContext measureOnce(host, sizeBytes, warmupBytes, onProgress)
            } catch (failure: IOException) {
                lastFailure = failure
            }
        }
        throw lastFailure ?: MeasurementException("speedtest unavailable")
    }

    /** Measures several disjoint ranges concurrently while keeping the total
     *  selected byte count unchanged. This matches real application/Speedtest
     *  usage much better than a single TCP flow and avoids misreading per-flow
     *  VPN/TCP bottlenecks as the capacity of the whole tunnel. */
    private suspend fun measureOnce(
        host: String,
        sizeBytes: Long,
        warmupBytes: Long,
        onProgress: (Float, Double?) -> Unit,
    ): Result {
        val chunks = splitChunks(sizeBytes, warmupBytes, ParallelConnections)
        val startedAt = System.nanoTime()
        val maxDurationNanos = maxDurationNanos(sizeBytes + warmupBytes)
        val measuredTotal = AtomicLong(0)
        val firstByteNanos = AtomicLong(0)
        coroutineScope {
            chunks.map { chunk ->
                async {
                    measureStream(host, chunk, startedAt, maxDurationNanos) { newlyMeasured ->
                        val now = System.nanoTime()
                        firstByteNanos.compareAndSet(0, now)
                        val measured = measuredTotal.addAndGet(newlyMeasured)
                        val firstByteAt = firstByteNanos.get()
                        val elapsedNanos = now - firstByteAt
                        val liveMbps = if (elapsedNanos > 250_000_000L) {
                            measured * 8.0 / (elapsedNanos / 1_000_000_000.0) / 1_000_000.0
                        } else {
                            null
                        }
                        onProgress((measured.toDouble() / sizeBytes.toDouble()).toFloat().coerceAtMost(1f), liveMbps)
                    }
                }
            }.awaitAll()
        }
        if (!coroutineContext.isActive) throw MeasurementException("cancelled")
        val measured = measuredTotal.get()
        if (measured < sizeBytes / 2) throw MeasurementException("truncated")
        val firstByteAt = firstByteNanos.get()
        val elapsedNanos = System.nanoTime() - (if (firstByteAt > 0) firstByteAt else startedAt)
        return Result(bytes = measured, elapsedMs = elapsedNanos / 1_000_000)
    }

    private data class StreamChunk(
        val rangeStart: Long,
        val warmupBytes: Long,
        val measuredBytes: Long,
    ) {
        val totalBytes: Long get() = warmupBytes + measuredBytes
    }

    private fun splitChunks(sizeBytes: Long, warmupBytes: Long, connections: Int): List<StreamChunk> {
        val measuredBase = sizeBytes / connections
        val measuredRemainder = (sizeBytes % connections).toInt()
        val warmupBase = warmupBytes / connections
        val warmupRemainder = (warmupBytes % connections).toInt()
        var offset = 0L
        return (0 until connections).map { index ->
            val measured = measuredBase + if (index < measuredRemainder) 1 else 0
            val warmup = warmupBase + if (index < warmupRemainder) 1 else 0
            val chunk = StreamChunk(offset, warmup, measured)
            offset += chunk.totalBytes
            chunk
        }
    }

    private suspend fun measureStream(
        host: String,
        chunk: StreamChunk,
        startedAt: Long,
        maxDurationNanos: Long,
        onMeasuredBytes: (Long) -> Unit,
    ) {
        val url = URL("$host/vpn/speedtest.bin")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            useCaches = false
            setRequestProperty("User-Agent", "plexus-vpn-speedtest")
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Range", "bytes=${chunk.rangeStart}-${chunk.rangeStart + chunk.totalBytes - 1}")
        }
        try {
            connection.connect()
            val responseCode = connection.responseCode
            if (responseCode >= 500) throw IOException("speedtest host unavailable: $responseCode")
            if (responseCode !in 200..299) throw MeasurementException("http $responseCode")
            val input = connection.inputStream
            var transferred = 0L
            var measured = 0L
            var stallWindowStartedAt = System.nanoTime()
            var stallWindowStartBytes = 0L
            val buffer = ByteArray(64 * 1024)
            input.use { stream ->
                val cancellationCloser = CoroutineScope(coroutineContext).launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        runCatching { stream.close() }
                        connection.disconnect()
                    }
                }
                try {
                    while (coroutineContext.isActive && measured < chunk.measuredBytes) {
                        val nowBeforeRead = System.nanoTime()
                        if (nowBeforeRead - startedAt > maxDurationNanos) throw MeasurementException("timeout")
                        if (nowBeforeRead - stallWindowStartedAt > StallTimeoutNanos &&
                            measured - stallWindowStartBytes < StallMinimumBytes
                        ) {
                            throw MeasurementException("stalled")
                        }
                        val remaining = (chunk.totalBytes - transferred).coerceAtMost(buffer.size.toLong()).toInt()
                        if (remaining <= 0) break
                        val before = transferred
                        val read = try {
                            stream.read(buffer, 0, remaining)
                        } catch (failure: IOException) {
                            if (!coroutineContext.isActive) throw MeasurementException("cancelled")
                            if (measured >= chunk.measuredBytes / 2) -1 else throw failure
                        }
                        if (read < 0) break
                        transferred += read
                        val measuredBefore = (before - chunk.warmupBytes).coerceAtLeast(0L)
                        val measuredAfter = (transferred - chunk.warmupBytes).coerceAtLeast(0L)
                        val newlyMeasured = measuredAfter - measuredBefore
                        if (newlyMeasured > 0) {
                            measured += newlyMeasured
                            if (measured - stallWindowStartBytes >= StallMinimumBytes) {
                                stallWindowStartedAt = System.nanoTime()
                                stallWindowStartBytes = measured
                            }
                            onMeasuredBytes(newlyMeasured)
                        }
                    }
                } finally {
                    cancellationCloser.cancel()
                }
            }
            if (!coroutineContext.isActive) throw MeasurementException("cancelled")
            if (measured < chunk.measuredBytes / 2) throw MeasurementException("truncated")
        } finally {
            connection.disconnect()
        }
    }

    private fun maxDurationNanos(totalBytes: Long): Long {
        val mib = (totalBytes + 1024 * 1024 - 1) / (1024 * 1024)
        return (10_000L + mib * 2_000L) * 1_000_000L
    }

    private const val ParallelConnections = 4
    private const val StallTimeoutNanos = 8_000_000_000L
    private const val StallMinimumBytes = 32L * 1024L

    private val SpeedTestHosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
}
