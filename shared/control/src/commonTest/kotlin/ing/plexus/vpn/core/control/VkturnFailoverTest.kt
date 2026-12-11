package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VkturnFailoverTest {
    private val network = "wifi:test"

    @Test
    fun `vkturn candidates are synthetic reserve endpoints per exit`() {
        val moscowDirect = endpoint("direct-msk", EndpointRouteClass.Direct, title = "Moscow")
        val moscowRelay = endpoint("relay-msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val finlandDirect = endpoint("direct-fin", EndpointRouteClass.Direct, title = "Finland")

        val candidates = TransportFailoverPolicy.vkturnCandidates(
            listOf(moscowDirect, moscowRelay, finlandDirect),
        )

        assertEquals(2, candidates.size)
        val moscow = candidates.first { it.title == "Moscow" }
        assertEquals("moscow:vkturn", moscow.id)
        assertEquals(TransportProtocol.AmneziaWg, moscow.protocol)
        assertTrue(TransportFailoverPolicy.isReserveTransport(moscow))
        assertFalse(TransportFailoverPolicy.isPrimaryTransport(moscow))
        assertTrue(TransportFailoverPolicy.sameExit(moscow, moscowDirect))
        assertFalse(TransportFailoverPolicy.sameExit(moscow, finlandDirect))
    }

    @Test
    fun `vkturn candidates skip unsupported exits`() {
        val dead = endpoint("dead", EndpointRouteClass.Direct, title = "Nowhere")
            .copy(protocol = TransportProtocol.Unsupported)
        assertEquals(emptyList(), TransportFailoverPolicy.vkturnCandidates(listOf(dead)))
    }

    @Test
    fun `plan keeps vkturn in the same-exit reserve set`() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Moscow")
        val vkturn = TransportFailoverPolicy.vkturnCandidates(listOf(direct)).single()
        val plan = TransportFailoverPolicy.plan(
            endpoints = listOf(direct, vkturn),
            preferredEndpointId = direct.id,
        )
        assertEquals(setOf(direct.id, vkturn.id), plan.endpoints.map { it.id }.toSet())
        assertEquals(listOf(vkturn.id), plan.reserveEndpoints.map { it.id })
        assertEquals(listOf(direct.id), plan.primaryEndpoints.map { it.id })
    }

    @Test
    fun `vkturn ranks last but stays inside the candidate window`() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Moscow")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Moscow")
        val xhttp = endpoint(
            "xhttp",
            EndpointRouteClass.XhttpFallback,
            title = "Moscow",
            protocol = TransportProtocol.VlessXhttp,
        )
        val vkturn = TransportFailoverPolicy.vkturnCandidates(listOf(direct, relay, xhttp)).single()

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay, xhttp, vkturn),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(vkturn.id, ranked.last().endpoint.id)
        assertTrue(ranked.size == 4, "all four candidates keep a window seat")
    }

    @Test
    fun `recovery primaries resolve for a vkturn endpoint absent from the list`() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Moscow")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Moscow")
        val otherExit = endpoint("direct-fin", EndpointRouteClass.Direct, title = "Finland")
        val vkturn = TransportFailoverPolicy.vkturnCandidates(listOf(direct)).single()

        val primaries = TransportFailoverPolicy.recoveryPrimaries(
            endpoints = listOf(direct, relay, otherExit),
            activeEndpoint = vkturn,
        )

        assertEquals(setOf(direct.id, relay.id), primaries.map { it.id }.toSet())
    }

    @Test
    fun `vkturn candidate ids are detected for the ui notice`() {
        val direct = endpoint("e1", EndpointRouteClass.Direct, "Finland")
        val vkturn = TransportFailoverPolicy.vkturnCandidates(listOf(direct)).single()

        assertTrue(TransportFailoverPolicy.isVkturnCandidateId(vkturn.id))
        assertFalse(TransportFailoverPolicy.isVkturnCandidateId(direct.id))
        assertFalse(TransportFailoverPolicy.isVkturnCandidateId(null))
    }

    private fun endpoint(
        id: String,
        routeClass: EndpointRouteClass,
        title: String,
        protocol: TransportProtocol = TransportProtocol.VlessReality,
    ) = Endpoint(
        id = id,
        title = title,
        protocol = protocol,
        server = "vpn.example",
        port = 443,
        uuid = "11111111-2222-3333-4444-555555555555",
        routeClass = routeClass,
    )
}
