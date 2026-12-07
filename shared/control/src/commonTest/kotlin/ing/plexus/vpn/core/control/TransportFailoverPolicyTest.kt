package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransportFailoverPolicyTest {
    private val network = "wifi:test"

    @Test
    fun connectPlanNeverCrossesTheSelectedExit() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val finlandReserve = endpoint("finland-xhttp", "Finland", TransportProtocol.VlessXhttp)
        val moscow = endpoint("moscow", "Moscow", TransportProtocol.VlessReality)

        val plan = TransportFailoverPolicy.plan(
            endpoints = listOf(finland, finlandReserve, moscow),
            preferredEndpointId = moscow.id,
        )

        assertEquals(listOf(moscow.id), plan.endpoints.map { it.id })
        assertEquals(listOf(moscow.id), plan.primaryEndpoints.map { it.id })
        assertTrue(plan.reserveEndpoints.isEmpty())
    }

    @Test
    fun legacyReserveSelectionFallsBackToPrimaryPreference() {
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)

        val plan = TransportFailoverPolicy.plan(
            endpoints = listOf(primary, reserve),
            preferredEndpointId = reserve.id,
        )

        assertEquals(primary.id, plan.preferredEndpointId)
        assertEquals(listOf(primary.id, reserve.id), plan.endpoints.map { it.id })
    }

    @Test
    fun recoveryPrimariesStayInsideTheReserveExit() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val finlandReserve = endpoint("finland-xhttp", "Finland", TransportProtocol.VlessXhttp)
        val moscow = endpoint("moscow", "Moscow", TransportProtocol.VlessReality)

        val primaries = TransportFailoverPolicy.recoveryPrimaries(
            endpoints = listOf(finland, finlandReserve, moscow),
            activeEndpoint = finlandReserve,
        )

        assertEquals(listOf(finland.id), primaries.map { it.id })
    }

    @Test
    fun reserveRowsAreHiddenWhilePrimaryHealthIsUnknownOrViable() {
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(primary, reserve),
            records = emptyList(),
            networkKey = network,
            activeEndpointId = null,
        )

        assertEquals(listOf(primary.id), visible.map { it.id })
    }

    @Test
    fun activeReserveRowStaysVisible() {
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(primary, reserve),
            records = emptyList(),
            networkKey = network,
            activeEndpointId = reserve.id,
        )

        assertEquals(listOf(primary.id, reserve.id), visible.map { it.id })
    }

    @Test
    fun reserveRowAppearsWhenEverySameExitPrimaryIsHardDown() {
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(primary.id, network, ConnectFailureClass.ConnectTimeout)
        }

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(primary, reserve),
            records = health.all(),
            networkKey = network,
            activeEndpointId = null,
        )

        assertEquals(listOf(primary.id, reserve.id), visible.map { it.id })
    }

    @Test
    fun reserveRowAppearsAfterRepeatedPrimaryServiceFailures() {
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(2) {
            health.recordPassiveFailure(primary.id, network, ConnectFailureClass.TunnelVerification)
        }

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(primary, reserve),
            records = health.all(),
            networkKey = network,
            activeEndpointId = null,
        )

        assertEquals(listOf(primary.id, reserve.id), visible.map { it.id })
    }

    @Test
    fun reserveWithoutPrimaryStaysVisible() {
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(reserve),
            records = emptyList(),
            networkKey = network,
            activeEndpointId = null,
        )

        assertEquals(listOf(reserve.id), visible.map { it.id })
    }

    @Test
    fun reserveClassifierUsesProtocolOrLegacyRouteClass() {
        val byProtocol = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp, EndpointRouteClass.Direct)
        val byRouteClass = endpoint("legacy", "Finland", TransportProtocol.VlessTls, EndpointRouteClass.XhttpFallback)
        val primary = endpoint("primary", "Finland", TransportProtocol.VlessReality)

        assertTrue(TransportFailoverPolicy.isReserveTransport(byProtocol))
        assertTrue(TransportFailoverPolicy.isReserveTransport(byRouteClass))
        assertFalse(TransportFailoverPolicy.isReserveTransport(primary))
    }

    private fun endpoint(
        id: String,
        title: String,
        protocol: TransportProtocol,
        routeClass: EndpointRouteClass = EndpointRouteClass.Unknown,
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
