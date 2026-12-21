package ing.plexus.vpn.update

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/** Resumable parallel range downloader for immutable update artifacts. HTTP/1.1
 * is deliberate here: parallel HTTP/2 streams can share one TCP connection and
 * therefore one congestion window, which is exactly the per-flow bottleneck this
 * downloader exists to avoid. */
internal class ParallelArtifactDownloader(
    private val client: OkHttpClient = defaultClient(),
    private val maxAttemptsPerChunk: Int = DefaultMaxAttemptsPerChunk,
) {
    data class ArtifactDownloadReport(
        val chunks: List<ChunkDownload>,
    )

    data class ChunkDownload(
        val url: String?,
        val attempts: Int,
    )

    suspend fun download(
        urls: List<String>,
        sizeBytes: Long,
        chunkFile: (Int) -> File,
    ): ArtifactDownloadReport {
        require(urls.isNotEmpty()) { "at least one artifact URL is required" }
        val ranges = UpdateDownloadChunks.ranges(sizeBytes)
        val chunks = coroutineScope {
            ranges.mapIndexed { index, range ->
                async(Dispatchers.IO) {
                    downloadChunkWithRetries(urls, range, sizeBytes, chunkFile(index))
                }
            }.awaitAll()
        }
        return ArtifactDownloadReport(chunks)
    }

    private suspend fun downloadChunkWithRetries(
        urls: List<String>,
        range: LongRange,
        sizeBytes: Long,
        file: File,
    ): ChunkDownload {
        var lastFailure: IOException? = null
        repeat(maxAttemptsPerChunk) { attemptIndex ->
            currentCoroutineContext().ensureActive()
            val url = urls[attemptIndex % urls.size]
            try {
                val fetched = downloadChunkOnce(url, range, sizeBytes, file)
                return ChunkDownload(
                    url = if (fetched) url else null,
                    attempts = if (fetched) attemptIndex + 1 else 0,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                lastFailure = failure
                if (attemptIndex + 1 < maxAttemptsPerChunk) {
                    delay(RetryBackoffBaseMs * (1L shl attemptIndex))
                }
            }
        }
        throw lastFailure ?: IOException("update artifact chunk failed")
    }

    private suspend fun downloadChunkOnce(
        url: String,
        range: LongRange,
        sizeBytes: Long,
        file: File,
    ): Boolean {
        val expectedBytes = range.endInclusive - range.start + 1L
        var existingBytes = if (file.isFile) file.length() else 0L
        if (existingBytes > expectedBytes) {
            if (!file.delete()) throw IOException("stale update chunk is locked")
            existingBytes = 0L
        }
        if (existingBytes == expectedBytes) return false
        file.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) throw IOException("update chunk storage unavailable")
        }

        val rangeStart = range.start + existingBytes
        val rangeEnd = range.endInclusive
        val remainingBytes = rangeEnd - rangeStart + 1L
        val wholeFile = range.start == 0L && range.endInclusive == sizeBytes - 1L
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream")
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$rangeStart-$rangeEnd")
            .header("User-Agent", "plexus-vpn-android/0.3")
            .build()
        val call = client.newCall(request)
        // The stable coroutine API offers no cancellation-onset hook, and a plain
        // completion handler fires too late to matter: this coroutine's job can only
        // reach its terminal state after the blocking socket read below returns,
        // which is exactly what cancellation is supposed to interrupt. A child
        // watcher suspended at a cancellable point instead resumes the moment
        // cancellation is requested and aborts the call, unblocking the read.
        // call.cancel() is idempotent, so the watcher's normal-completion path
        // needs no filtering.
        val cancelWatcher = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.IO) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                validateResponse(
                    statusCode = response.code,
                    contentRange = response.header("Content-Range"),
                    expectedStart = rangeStart,
                    expectedEnd = rangeEnd,
                    sizeBytes = sizeBytes,
                    wholeFile = wholeFile,
                )
                response.body.byteStream().use { input ->
                    FileOutputStream(file, true).use { output ->
                        val buffer = ByteArray(CopyBufferBytes)
                        var written = 0L
                        while (written < remainingBytes) {
                            currentCoroutineContext().ensureActive()
                            val wanted = (remainingBytes - written).coerceAtMost(buffer.size.toLong()).toInt()
                            val read = input.read(buffer, 0, wanted)
                            if (read < 0) break
                            if (read > 0) {
                                output.write(buffer, 0, read)
                                written += read
                            }
                        }
                        if (written != remainingBytes) throw IOException("update artifact chunk truncated")
                    }
                }
            }
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            throw failure
        } finally {
            cancelWatcher.cancel()
        }
        return true
    }

    private fun validateResponse(
        statusCode: Int,
        contentRange: String?,
        expectedStart: Long,
        expectedEnd: Long,
        sizeBytes: Long,
        wholeFile: Boolean,
    ) {
        if (wholeFile && statusCode == 200) return
        if (statusCode != 206) throw IOException("update artifact range unavailable: $statusCode")
        val parsed = parseContentRange(contentRange) ?: throw IOException("update artifact content-range missing")
        if (parsed.start != expectedStart || parsed.endInclusive != expectedEnd) {
            throw IOException("update artifact content-range mismatch")
        }
        if (parsed.totalBytes != null && parsed.totalBytes != sizeBytes) {
            throw IOException("update artifact size mismatch")
        }
    }

    private data class ContentRange(
        val start: Long,
        val endInclusive: Long,
        val totalBytes: Long?,
    )

    private fun parseContentRange(value: String?): ContentRange? {
        val match = ContentRangePattern.matchEntire(value?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
        return ContentRange(start, end, total)
    }

    companion object {
        private const val DefaultMaxAttemptsPerChunk = 4
        private const val RetryBackoffBaseMs = 1_000L
        private const val ConnectTimeoutMs = 10_000L
        private const val ReadTimeoutMs = 20_000L
        private const val CopyBufferBytes = 64 * 1024
        private val ContentRangePattern = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(ConnectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(ReadTimeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
