package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

class EndpointSelectionPolicyTest {
    private val network = "wifi:test"

    @Test
    fun connectLevelFailureRateDominatesStaticRelayPreference() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        repeat(7) {
            health.recordConnectSuccess(msk.id, network, 180)
            now++
        }
        repeat(3) {
            health.recordConnectFailure(msk.id, network, ConnectFailureClass.ConnectTimeout)
            now++
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(listOf(direct.id, msk.id), ranked.map { it.endpoint.id })
        assertEquals(10, ranked.first { it.endpoint.id == msk.id }.assessment.connectAttempts)
        assertEquals(0.3, ranked.first { it.endpoint.id == msk.id }.assessment.connectFailureRate, 0.0001)
    }

    @Test
    fun freshNetworkPrefersDirectBeforeRelay() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(listOf(direct.id, msk.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun russianNetworkPrefersRussianRelayBeforeTheCloudflareReserve() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(reserve, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:home;cc=ru",
        )

        assertEquals(listOf(relay.id, reserve.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun foreignNetworkDoesNotTreatTheRussianRelayAsLocal() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:hotel;cc=de",
        )

        assertEquals(listOf(reserve.id, relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun stableDirectFailureMemoryPrefersTheRelayOnThatNetwork() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(direct.id, network, ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, msk),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(msk.id, ranked.first().endpoint.id)
    }

    @Test
    fun perNetworkHealthDoesNotLeakIntoAnotherNetwork() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        repeat(4) { health.recordConnectFailure(msk.id, "wifi:home", ConnectFailureClass.ConnectTimeout) }

        val cellularRank = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = "cellular",
        )

        assertEquals(0, cellularRank.single().assessment.connectAttempts)
        assertEquals(0.0, cellularRank.single().assessment.connectFailureRate, 0.0001)
    }

    @Test
    fun reconnectHysteresisKeepsCurrentEndpointWhenChallengerIsOnlySlightlyBetter() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        health.recordPassiveSuccess(direct.id, network, 1_500)
        health.recordPassiveSuccess(msk.id, network, 200)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = direct.id,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
    }

    @Test
    fun manualPreferenceOverridesCurrentEndpointStickiness() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = emptyList(),
            preferredEndpointId = direct.id,
            networkKey = network,
            currentEndpointId = msk.id,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
    }

    @Test
    fun reconnectHysteresisYieldsWhenCurrentEndpointIsClearlyWorse() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        repeat(3) { health.recordConnectFailure(direct.id, network, ConnectFailureClass.ConnectTimeout) }
        repeat(7) { health.recordConnectSuccess(direct.id, network, 200) }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = msk.id,
            networkKey = network,
            currentEndpointId = direct.id,
        )

        assertEquals(msk.id, ranked.first().endpoint.id)
    }

    @Test
    fun equalScoreEndpointsKeepStableOrderForTheSameSalt() {
        val relays = (1..4).map { endpoint("r$it", EndpointRouteClass.MskRelay, title = "relay-$it") }
        val first = EndpointSelectionPolicy.rank(
            endpoints = relays,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-a",
        ).map { it.endpoint.id }
        val second = EndpointSelectionPolicy.rank(
            endpoints = relays.shuffled(),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-a",
        ).map { it.endpoint.id }
        assertEquals(first, second)
    }

    @Test
    fun equalScoreEndpointsSpreadAcrossTheFleet() {
        val relays = (1..4).map { endpoint("r$it", EndpointRouteClass.MskRelay, title = "relay-$it") }
        val leaders = (1..40).map { index ->
            EndpointSelectionPolicy.rank(
                endpoints = relays,
                records = emptyList(),
                preferredEndpointId = null,
                networkKey = network,
                tiebreakSalt = "installation-$index",
            ).first().endpoint.id
        }.toSet()
        assert(leaders.size > 1) { "fleet converged on a single leader: $leaders" }
    }

    @Test
    fun nullSaltKeepsDeterministicTitleOrdering() {
        val relays = listOf(
            endpoint("r1", EndpointRouteClass.MskRelay, title = "relay-d"),
            endpoint("r2", EndpointRouteClass.MskRelay, title = "relay-b"),
        )
        val ranked = EndpointSelectionPolicy.rank(
            endpoints = relays,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )
        assertEquals(listOf("relay-b", "relay-d"), ranked.map { it.endpoint.title })
    }

    @Test
    fun manualReservePreferenceDoesNotOverrideAPrimaryOfTheSameExit() {
        val primary = endpoint("primary", EndpointRouteClass.Direct, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(primary, reserve),
            records = emptyList(),
            preferredEndpointId = reserve.id,
            networkKey = network,
        )

        assertEquals(primary.id, ranked.first().endpoint.id)
        assertEquals(listOf("manual-reserve:+0"), ranked.first { it.endpoint.id == reserve.id }.reasons.filter { it.startsWith("manual") })
    }

    @Test
    fun reserveTransportIsNeverBuriedOutsideTheCandidateWindow() {
        val primaries = (1..3).map {
            endpoint("primary-$it", EndpointRouteClass.Direct, title = "Finland", server = "edge-$it.example")
        }
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = primaries + reserve,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(3, ranked.size)
        assertEquals(reserve.id, ranked[2].endpoint.id)
    }

    @Test
    fun hardDownReserveTransportDoesNotGetAGuaranteedSeat() {
        val primaries = (1..3).map {
            endpoint("primary-$it", EndpointRouteClass.Direct, title = "Finland", server = "edge-$it.example")
        }
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(reserve.id, network, ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = primaries + reserve,
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(3, ranked.size)
        assertEquals(null, ranked.firstOrNull { it.endpoint.id == reserve.id })
    }

    @Test
    fun directDecoyVariantsCollapseIntoOneSlotAndKeepTheRelayInWindow() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "cdn.example",
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu, relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(3, ranked.size, "the second decoy must not consume a candidate slot")
        assertEquals(listOf(directRu.id, relay.id, reserve.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun russianNetworksLeadWithTheRuDecoyAndForeignNetworksWithThePrimaryDecoy() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")

        val russian = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )
        val foreign = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=de",
        )

        assertEquals(directRu.id, russian.first().endpoint.id)
        assertEquals(direct.id, foreign.first().endpoint.id)
    }

    private fun endpoint(
        id: String,
        routeClass: EndpointRouteClass,
        title: String,
        protocol: TransportProtocol = TransportProtocol.VlessReality,
        server: String = "vpn.example",
        port: Int = 443,
        routeId: String? = null,
    ) = Endpoint(
        id = id,
        title = title,
        protocol = protocol,
        server = server,
        port = port,
        uuid = "11111111-2222-3333-4444-555555555555",
        routeClass = routeClass,
        routeId = routeId,
    )
}
