package ing.plexus.vpn.update

import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParallelArtifactDownloaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `chunk ranges are bounded disjoint and complete`() {
        assertEquals(
            listOf(0L..2L, 3L..5L, 6L..7L, 8L..9L),
            UpdateDownloadChunks.ranges(10L),
        )
        assertEquals(listOf(0L..0L, 1L..1L), UpdateDownloadChunks.ranges(2L))
    }

    @Test
    fun `parallel ranges are fetched and reassembled exactly`() = runTest {
        val bytes = artifactBytes(128 * 1024 + 123)
        val seenRanges = Collections.synchronizedList(mutableListOf<String?>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                seenRanges += range
                return rangeResponse(bytes, range)
            }
        }

        val report = ParallelArtifactDownloader().download(
            urls = listOf(server.url("/artifact.apk").toString()),
            sizeBytes = bytes.size.toLong(),
        ) { index -> chunkFile(index) }

        val ranges = UpdateDownloadChunks.ranges(bytes.size.toLong())
        assertEquals(ranges.size, report.chunks.size)
        assertTrue(
            report.chunks.all { chunk ->
                chunk.attempts == 1 && chunk.url?.startsWith(server.url("/").toString()) == true
            },
        )
        assertEquals(
            ranges.map { "bytes=${it.start}-${it.endInclusive}" }.toSet(),
            seenRanges.toSet(),
        )
        ranges.forEachIndexed { index, range ->
            val expected = bytes.copyOfRange(range.start.toInt(), range.endInclusive.toInt() + 1)
            assertArrayEquals(expected, chunkFile(index).readBytes())
        }
    }

    @Test
    fun `partial chunk resumes from its existing byte count`() = runTest {
        val bytes = artifactBytes(64 * 1024)
        val firstRange = UpdateDownloadChunks.ranges(bytes.size.toLong()).first()
        val prefilled = 257
        chunkFile(0).writeBytes(bytes.copyOfRange(0, prefilled))
        val seenRanges = Collections.synchronizedList(mutableListOf<String?>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.headers["Range"]
                seenRanges += range
                return rangeResponse(bytes, range)
            }
        }

        ParallelArtifactDownloader().download(
            urls = listOf(server.url("/artifact.apk").toString()),
            sizeBytes = bytes.size.toLong(),
        ) { index -> chunkFile(index) }

        assertTrue("bytes=${firstRange.start + prefilled}-${firstRange.endInclusive}" in seenRanges)
        assertTrue("bytes=${firstRange.start}-${firstRange.endInclusive}" !in seenRanges)
    }

    @Test
    fun `complete chunks resume without artifact requests`() = runTest {
        val bytes = artifactBytes(64 * 1024)
        UpdateDownloadChunks.ranges(bytes.size.toLong()).forEachIndexed { index, range ->
            val segment = bytes.copyOfRange(range.start.toInt(), range.endInclusive.toInt() + 1)
            chunkFile(index).writeBytes(segment)
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(500).build()
        }

        val report = ParallelArtifactDownloader().download(
            urls = listOf(server.url("/artifact.apk").toString()),
            sizeBytes = bytes.size.toLong(),
        ) { index -> chunkFile(index) }

        assertTrue(report.chunks.all { chunk -> chunk.url == null && chunk.attempts == 0 })
    }

    @Test
    fun `mirror host is used when preferred host fails`() = runTest {
        val bytes = artifactBytes(64 * 1024)
        val fallback = MockWebServer()
        fallback.start()
        try {
            val primaryRequests = Collections.synchronizedList(mutableListOf<String?>())
            val fallbackRequests = Collections.synchronizedList(mutableListOf<String?>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    primaryRequests += request.headers["Range"]
                    return MockResponse.Builder().code(500).build()
                }
            }
            fallback.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val range = request.headers["Range"]
                    fallbackRequests += range
                    return rangeResponse(bytes, range)
                }
            }

            val report = ParallelArtifactDownloader(maxAttemptsPerChunk = 2).download(
                urls = listOf(
                    server.url("/artifact.apk").toString(),
                    fallback.url("/artifact.apk").toString(),
                ),
                sizeBytes = bytes.size.toLong(),
            ) { index -> chunkFile(index) }

            assertEquals(UpdateDownloadChunks.ranges(bytes.size.toLong()).size, primaryRequests.size)
            assertEquals(UpdateDownloadChunks.ranges(bytes.size.toLong()).size, fallbackRequests.size)
            assertTrue(
                report.chunks.all { chunk ->
                    chunk.attempts == 2 && chunk.url?.startsWith(fallback.url("/").toString()) == true
                },
            )
        } finally {
            fallback.close()
        }
    }

    @Test
    fun `cancellation stops in flight range requests`() = runBlocking {
        val bytes = artifactBytes(64 * 1024)
        val dispatchedRequests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                dispatchedRequests.incrementAndGet()
                return rangeResponse(bytes, request.headers["Range"])
                    .newBuilder()
                    .bodyDelay(5, TimeUnit.SECONDS)
                    .build()
            }
        }
        val downloadJob = launch(Dispatchers.IO) {
            ParallelArtifactDownloader(maxAttemptsPerChunk = 1).download(
                urls = listOf(server.url("/artifact.apk").toString()),
                sizeBytes = bytes.size.toLong(),
            ) { index -> chunkFile(index) }
        }
        val expectedRequests = UpdateDownloadChunks.ranges(bytes.size.toLong()).size
        val deadlineMs = System.currentTimeMillis() + 2_000L
        while (dispatchedRequests.get() < expectedRequests && System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(10)
        }
        assertEquals(expectedRequests, dispatchedRequests.get())

        withTimeout(1_500L) { downloadJob.cancelAndJoin() }
    }

    @Test
    fun `plain full response is rejected for a multi chunk artifact`() = runTest {
        val bytes = artifactBytes(64 * 1024)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder()
                    .code(200)
                    .body(Buffer().write(bytes))
                    .build()
        }

        try {
            ParallelArtifactDownloader(maxAttemptsPerChunk = 1).download(
                urls = listOf(server.url("/artifact.apk").toString()),
                sizeBytes = bytes.size.toLong(),
            ) { index -> chunkFile(index) }
            fail("multi-chunk artifact must require partial content responses")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("range"))
        }
    }

    @Test
    fun `mismatched content range is rejected`() = runTest {
        val bytes = artifactBytes(64 * 1024)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder()
                    .code(206)
                    .addHeader("Content-Range", "bytes 0-0/${bytes.size}")
                    .body(Buffer().write(byteArrayOf(0)))
                    .build()
        }

        try {
            ParallelArtifactDownloader(maxAttemptsPerChunk = 1).download(
                urls = listOf(server.url("/artifact.apk").toString()),
                sizeBytes = bytes.size.toLong(),
            ) { index -> chunkFile(index) }
            fail("content-range mismatch must fail closed")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("content-range"))
        }
    }

    private fun chunkFile(index: Int): File =
        File(temporaryFolder.root, "artifact.apk.part$index").apply { parentFile?.mkdirs() }

    private fun artifactBytes(size: Int): ByteArray =
        ByteArray(size) { index -> ((index * 31 + 17) % 251).toByte() }

    private fun rangeResponse(bytes: ByteArray, rangeHeader: String?): MockResponse {
        val match = Regex("^bytes=(\\d+)-(\\d+)$").matchEntire(rangeHeader.orEmpty())
            ?: return MockResponse.Builder().code(416).build()
        val start = match.groupValues[1].toInt()
        val endInclusive = match.groupValues[2].toInt()
        if (start < 0 || endInclusive < start || endInclusive >= bytes.size) {
            return MockResponse.Builder().code(416).build()
        }
        val payload = bytes.copyOfRange(start, endInclusive + 1)
        return MockResponse.Builder()
            .code(206)
            .addHeader("Content-Range", "bytes $start-$endInclusive/${bytes.size}")
            .body(Buffer().write(payload))
            .build()
    }
}
