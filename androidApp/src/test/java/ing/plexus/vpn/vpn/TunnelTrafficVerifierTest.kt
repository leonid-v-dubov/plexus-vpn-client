package ing.plexus.vpn.vpn

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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
    fun `dns failure is plane-specific and does not require tcp evidence`() {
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
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Dns, result.failureLayer)
        assertEquals(InTunnelDnsCanary.Outcome.Timeout, result.dnsOutcome)
        assertEquals(InTunnelDnsCanary.MaxProbeTimeoutMs, dnsBudgetMs)
        assertEquals(0, requests.get())
    }

    @Test
    fun `healthy dns and tcp planes combine into verification success`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(204).build()
        }
        val verifier = TunnelTrafficVerifier(
            dnsProbe = { _, _ -> InTunnelDnsCanary.Result(true, InTunnelDnsCanary.Outcome.Success, 37) },
            probeUrls = listOf(server.url("/probe").toString()),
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
        )

        val result = verifier.verifyOnce(5_000, dnsServer = "10.0.0.2")

        assertFalse(result.success)
        assertEquals(TunnelTrafficVerifier.FailureLayer.Tcp, result.failureLayer)
        assertEquals(InTunnelDnsCanary.Outcome.Success, result.dnsOutcome)
        assertEquals(2, server.requestCount)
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
        )

        val result = verifier.verifyDnsOnly("10.0.0.2", 5_000)

        assertTrue(result.success)
        assertEquals("10.0.0.2", observedServer)
        assertEquals(44L, result.latencyMs)
        assertEquals(44L, result.dnsLatencyMs)
        assertEquals(0, server.requestCount)
    }
}
