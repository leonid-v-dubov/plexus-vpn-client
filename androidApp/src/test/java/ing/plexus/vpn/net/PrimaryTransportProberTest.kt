package ing.plexus.vpn.net

import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import org.junit.Assert.assertEquals
import org.junit.Test

class PrimaryTransportProberTest {
    @Test
    fun protectObservesAMaterializedSocketBeforeConnect() {
        var boundWhenProtected: Boolean? = null

        val result = PrimaryTransportProber().probe(endpoint(), timeoutMs = 1_000) { socket ->
            boundWhenProtected = socket.isBound
            false
        }

        assertEquals(true, boundWhenProtected)
        assertEquals(ConnectFailureClass.VpnInterface, result.failureClass)
    }

    private fun endpoint() = Endpoint(
        id = "direct",
        title = "Direct",
        protocol = TransportProtocol.VlessReality,
        server = "127.0.0.1",
        port = 1,
        routeClass = EndpointRouteClass.Direct,
    )
}
