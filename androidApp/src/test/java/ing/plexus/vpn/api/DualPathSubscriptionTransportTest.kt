package ing.plexus.vpn.api

import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DualPathSubscriptionTransportTest {

    private class FakeTransport(
        val name: String,
        vararg val outcomes: SubscriptionTransportResult,
        val calls: MutableList<String>,
    ) : SubscriptionTransport {
        private var index = 0
        override fun GET(url: String, accept: String): SubscriptionTransportResult {
            calls.add(name)
            return outcomes[(index++).coerceAtMost(outcomes.size - 1)]
        }
    }

    private fun success() = SubscriptionTransportResult.Success(SubscriptionHttpResponse(200, "vless://x"))
    private fun failure(kind: SubscriptionTransportFailureKind, status: Int? = null) =
        SubscriptionTransportResult.Failure(kind, status)

    @Test
    fun `tunnel connected prefers the default route`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", success(), calls = calls)
        val viaPhysical = FakeTransport("physical", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = true, "https://x", "*/*",
        )

        assertTrue(result is SubscriptionTransportResult.Success)
        assertEquals(listOf("default"), calls)
    }

    @Test
    fun `tunnel disconnected prefers the physical route`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", success(), calls = calls)
        val viaPhysical = FakeTransport("physical", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = false, "https://x", "*/*",
        )

        assertTrue(result is SubscriptionTransportResult.Success)
        assertEquals(listOf("physical"), calls)
    }

    @Test
    fun `network failure on the preferred path falls through to the other`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", failure(SubscriptionTransportFailureKind.Network), calls = calls)
        val viaPhysical = FakeTransport("physical", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = true, "https://x", "*/*",
        )

        assertTrue(result is SubscriptionTransportResult.Success)
        assertEquals(listOf("default", "physical"), calls)
    }

    @Test
    fun `tls failure falls through to the other path`() {
        val calls = mutableListOf<String>()
        val viaPhysical = FakeTransport("physical", failure(SubscriptionTransportFailureKind.Tls), calls = calls)
        val viaDefault = FakeTransport("default", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = false, "https://x", "*/*",
        )

        assertTrue(result is SubscriptionTransportResult.Success)
        assertEquals(listOf("physical", "default"), calls)
    }

    @Test
    fun `a definitive http answer never falls through`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", failure(SubscriptionTransportFailureKind.Http, 403), calls = calls)
        val viaPhysical = FakeTransport("physical", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = true, "https://x", "*/*",
        )

        val failureResult = result as SubscriptionTransportResult.Failure
        assertEquals(SubscriptionTransportFailureKind.Http, failureResult.kind)
        assertEquals(403, failureResult.status)
        assertEquals(listOf("default"), calls)
    }

    @Test
    fun `network failure on both paths reports the failure`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", failure(SubscriptionTransportFailureKind.Network), calls = calls)
        val viaPhysical = FakeTransport("physical", failure(SubscriptionTransportFailureKind.Network), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            viaPhysical, viaDefault, tunnelConnected = false, "https://x", "*/*",
        )

        val failureResult = result as SubscriptionTransportResult.Failure
        assertEquals(SubscriptionTransportFailureKind.Network, failureResult.kind)
        assertEquals(listOf("physical", "default"), calls)
    }

    @Test
    fun `missing physical path degrades to the default route alone`() {
        val calls = mutableListOf<String>()
        val viaDefault = FakeTransport("default", success(), calls = calls)

        val result = DualPathSubscriptionTransport.fetchOrdered(
            null, viaDefault, tunnelConnected = false, "https://x", "*/*",
        )

        assertTrue(result is SubscriptionTransportResult.Success)
        assertEquals(listOf("default"), calls)
    }
}
