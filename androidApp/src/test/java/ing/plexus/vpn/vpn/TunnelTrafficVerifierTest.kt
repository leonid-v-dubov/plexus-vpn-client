package ing.plexus.vpn.vpn

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TunnelTrafficVerifierTest {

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
    fun `dns failure keeps failure-layer priority over tcp success`() {
        val requests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                return MockResponse.Builder().code(204).build()
            }
        }
        var dnsBudgetMs = 0L
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, timeoutMs ->
                dnsBudgetMs = timeoutMs
                InTunnelDnsCanary.Result(false, InTunnelDnsCanary.Outcome.Timeout, timeoutMs)
            },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Dns, result.failureLayer)
        assertEquals(InTunnelDnsCanary.Outcome.Timeout, result.dnsOutcome)
        assertEquals(5_000L / 2, dnsBudgetMs)
        // The planes run concurrently now: the TCP probe fires regardless of
        // the DNS verdict, but the DNS failure still wins the failure layer.
        assertEquals(1, requests.get())
    }

    @Test
    fun `dns canary probes concurrently with the http plane`() {
        val httpDone = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                httpDone.countDown()
                return MockResponse.Builder().code(204).build()
            }
        }
        val verifier = TunnelTrafficVerifier(
            // Only a parallel plane can observe the completed HTTP probe: a
            // sequential implementation would expire the await instead.
            dnsProbe = { _, _ ->
                val concurrent = httpDone.await(2, TimeUnit.SECONDS)
                if (concurrent) {
                    InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 15)
                } else {
                    InTunnelDnsCanary.Result(false, InTunnelDnsCanary.Outcome.Timeout, 0)
                }
            },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertTrue(result.success)
        assertEquals(15L, result.dnsLatencyMs)
    }

    @Test
    fun `dns failure keeps failure-layer priority over tcp failure`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(500).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(false, InTunnelDnsCanary.Outcome.Timeout, 250) },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Dns, result.failureLayer)
        assertEquals(InTunnelDnsCanary.Outcome.Timeout, result.dnsOutcome)
        assertEquals(250L, result.dnsLatencyMs)
    }

    @Test
    fun `unanswered canary inside the shared deadline fails as dns`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(204).build()
        }
        val verifier = TunnelTrafficVerifier(
            // Simulates a platform DNS path that ignores its budget entirely.
            dnsProbe = { _, _ ->
                Thread.sleep(6_000)
                InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 6_000)
            },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val started = System.nanoTime()
        val result = verifier.verifyOnce(400, dnsServer = "10.0.0.2")
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Dns, result.failureLayer)
        assertNull(result.dnsOutcome)
        assertTrue("the shared deadline must bound the dns plane, was ${elapsedMs}ms", elapsedMs < 3_000)
    }

    @Test
    fun `verify retries a failed attempt within the total deadline`() {
        val dnsCalls = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(204).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ ->
                if (dnsCalls.incrementAndGet() == 1) {
                    InTunnelDnsCanary.Result(false, InTunnelDnsCanary.Outcome.Timeout, 10)
                } else {
                    InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 10)
                }
            },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verify(5_000, attempts = 2, dnsServer = "10.0.0.2")

        assertTrue(result.success)
        assertEquals(2, dnsCalls.get())
    }

    @Test
    fun `healthy dns and tcp planes combine into verification success`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(204).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 37) },
            probeUrls = listOf(server.url("/probe").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertTrue(result.success)
        assertEquals(204, result.httpStatus)
        assertEquals(37L, result.dnsLatencyMs)
        assertEquals(InTunnelDnsCanary.Outcome.Success, result.dnsOutcome)
        assertNull(result.failureLayer)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `tcp failure remains distinguishable when dns is healthy`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(500).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 20) },
            probeUrls = listOf(
                server.url("/first").toString(),
                server.url("/second").toString(),
            ),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Tcp, result.failureLayer)
        assertEquals(InTunnelDnsCanary.Outcome.Success, result.dnsOutcome)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `http probe succeeds only after the required payload volume arrives`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(Buffer().write(ByteArray(32 * 1024))).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 20) },
            probeUrls = listOf(server.url("/bulk").toString()),
            requiredPayloadBytes = 32 * 1024,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertTrue(result.success)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `early-stalled http payload fails the tcp plane`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(Buffer().write(ByteArray(12 * 1024))).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 20) },
            probeUrls = listOf(server.url("/stalled").toString()),
            requiredPayloadBytes = 32 * 1024,
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Tcp, result.failureLayer)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `passive-mode dns evidence succeeds without an http probe`() {
        var observedServer: String? = null
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { dnsServer, _ ->
                observedServer = dnsServer
                InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 44)
            },
            probeUrls = listOf(server.url("/unused").toString()),
            requiredPayloadBytes = 0,
        )

        val result = verifier.verifyDnsOnly("10.0.0.2", 5_000)

        assertTrue(result.success)
        assertEquals("10.0.0.2", observedServer)
        assertEquals(44L, result.latencyMs)
        assertEquals(44L, result.dnsLatencyMs)
        assertEquals(0, server.requestCount)
    }
}
