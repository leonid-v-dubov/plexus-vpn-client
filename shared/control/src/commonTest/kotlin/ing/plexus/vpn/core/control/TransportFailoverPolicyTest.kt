package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointHealth
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransportFailoverPolicyTest {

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
    fun recoveryPrimariesCoverEveryPrimaryInARealisticSameExitFleet() {
        val finlandPrimaries = listOf(
            endpoint("direct", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct),
            endpoint("direct-alt", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct),
            endpoint("relay-a", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay),
            endpoint("relay-a-alt", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay),
            endpoint("relay-b", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay),
            endpoint("relay-b-alt", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay),
        )
        val finlandReserve = endpoint("finland-xhttp", "Finland", TransportProtocol.VlessXhttp, EndpointRouteClass.XhttpFallback)
        val otherExit = endpoint("moscow", "Moscow", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        val primaries = TransportFailoverPolicy.recoveryPrimaries(
            endpoints = finlandPrimaries + finlandReserve + otherExit,
            activeEndpoint = finlandReserve,
        )

        assertEquals(finlandPrimaries.map { it.id }.toSet(), primaries.map { it.id }.toSet())
    }

    @Test
    fun sameExitTransportsCollapseIntoOneLogicalRow() {
        val relay = endpoint("relay", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)
        val direct = endpoint("direct", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp, EndpointRouteClass.XhttpFallback)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(relay, direct, reserve),
            activeEndpointId = null,
        )

        assertEquals(listOf(direct.id), visible.map { it.id })
    }

    @Test
    fun v6DirectEntryDoesNotBecomeASeparateLogicalRow() {
        val direct = endpoint("direct", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val v6 = endpoint("direct-v6", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val relay = endpoint("relay", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(direct, v6, relay),
            activeEndpointId = null,
        )

        assertEquals(listOf(direct.id), visible.map { it.id },
            "the UI ping path probes one representative of the logical exit, not every address-family variant")
    }

    @Test
    fun activeReserveRepresentsTheSameSingleLogicalRow() {
        val direct = endpoint("direct", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp, EndpointRouteClass.XhttpFallback)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(direct, reserve),
            activeEndpointId = reserve.id,
        )

        assertEquals(listOf(reserve.id), visible.map { it.id })
    }

    @Test
    fun multiplePrimariesOfOneExitNeverAppearAsParallelRows() {
        val first = endpoint("first", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)
        val second = endpoint("second", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(first, second),
            activeEndpointId = null,
        )

        assertEquals(1, visible.size)
    }

    @Test
    fun differentExitsStaySeparate() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val moscow = endpoint("moscow", "Moscow", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(finland, moscow),
            activeEndpointId = null,
        )

        assertEquals(listOf(finland.id, moscow.id), visible.map { it.id })
    }

    @Test
    fun reserveWithoutPrimaryCanRepresentItsLogicalExit() {
        val reserve = endpoint("reserve", "Finland", TransportProtocol.VlessXhttp, EndpointRouteClass.XhttpFallback)

        val visible = TransportFailoverPolicy.visibleEndpoints(
            endpoints = listOf(reserve),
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

    @Test
    fun xhttpRealityIsAPrimaryTransportRatherThanTheCloudflareReserve() {
        val xhttpReality = endpoint(
            "direct-xhttp",
            "Finland",
            TransportProtocol.VlessXhttp,
            EndpointRouteClass.Direct,
            security = "reality",
            transport = "xhttp",
        )
        val cloudflare = endpoint(
            "reserve",
            "Finland",
            TransportProtocol.VlessXhttp,
            EndpointRouteClass.XhttpFallback,
            security = "tls",
            transport = "xhttp",
        )

        assertFalse(TransportFailoverPolicy.isReserveTransport(xhttpReality))
        assertTrue(TransportFailoverPolicy.isPrimaryTransport(xhttpReality))
        assertTrue(TransportFailoverPolicy.isReserveTransport(cloudflare))
    }

    @Test
    fun automaticEuropeanExitUsesTheFastestMeasuredNonRussianRow() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val sweden = endpoint("sweden", "Sweden", TransportProtocol.VlessReality)
        val moscow = endpoint("moscow", "Moscow", TransportProtocol.VlessReality)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, sweden, moscow),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(finland.id to 84, sweden.id to 31, moscow.id to 4),
        )

        assertEquals(sweden.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitIsDeterministicWithoutMeasurements() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val sweden = endpoint("sweden", "Sweden", TransportProtocol.VlessReality)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, sweden),
            activeEndpointId = null,
            latencyByEndpointId = emptyMap(),
        )

        assertEquals(finland.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitStepsAroundAFullyDownExitDespiteItsLowerPing() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val sick = endpoint("sick", "Nuremberg", TransportProtocol.VlessReality, health = EndpointHealth.Down)
        val sickRelay = endpoint("sick-relay", "Nuremberg", TransportProtocol.VlessReality, health = EndpointHealth.Down)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, sick, sickRelay),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(finland.id to 84, sick.id to 20, sickRelay.id to 25),
        )

        assertEquals(finland.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitKeepsAnExitWhoseRelayVariantStillLives() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality)
        val directDown = endpoint("nbg-direct", "Nuremberg", TransportProtocol.VlessReality, health = EndpointHealth.Down)
        val relayAlive = endpoint("nbg-relay", "Nuremberg", TransportProtocol.VlessReality, health = EndpointHealth.Unknown)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, directDown, relayAlive),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(finland.id to 84, directDown.id to 20, relayAlive.id to 30),
        )

        assertEquals(directDown.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitFallsBackToSickExitsWhenEveryEuropeanExitIsDown() {
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality, health = EndpointHealth.Down)
        val sick = endpoint("sick", "Nuremberg", TransportProtocol.VlessReality, health = EndpointHealth.Down)

        // With every lane down there is no honest latency evidence at all —
        // the beautiful handshake RTTs of DPI-killed lanes are exactly the
        // artifact this selection must not trust — so the resolution falls
        // back to the deterministic first row instead of ranking by them.
        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, sick),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(finland.id to 84, sick.id to 20),
        )

        assertEquals(finland.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitIgnoresTheFalsePingOfADownDirectLane() {
        // The DPI kill lands after the TCP handshake, so the dead direct lane
        // keeps measuring a beautiful 5ms — yet the row must be judged by its
        // living relay variant, not by the corpse's handshake.
        val finland = endpoint("finland", "Finland", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val directDown = endpoint("nbg-direct", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.Direct, health = EndpointHealth.Down)
        val relayAlive = endpoint("nbg-relay", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(finland, directDown, relayAlive),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(finland.id to 60, directDown.id to 5, relayAlive.id to 30),
        )

        // Nuremberg's metric is the cold-start relay estimate 30+45=75, so
        // Finland's honest 60 wins — under the ping-only logic the down
        // direct lane's false 5ms would have stolen the selection.
        assertEquals(finland.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitComparesRelayLanesByServerConnectLatency() {
        val helsinki = endpoint("hel-direct", "Helsinki", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val nbgDirect = endpoint("nbg-direct", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.Direct, health = EndpointHealth.Down)
        val nbgRelay = endpoint("nbg-relay", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay,
            laneConnectMs = 35)

        val resolved = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, nbgDirect, nbgRelay),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(helsinki.id to 60, nbgRelay.id to 15),
        )

        // The relay's 15ms entry ping covers only the visible first leg, but
        // the server-measured 35ms CONNECT leg makes the honest full path 50ms.
        assertEquals(nbgDirect.id, resolved?.id)
    }

    @Test
    fun automaticEuropeanExitCountsColdStartRelaysAtEntryPlusPenalty() {
        val helsinki = endpoint("hel-direct", "Helsinki", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val nbgDirect = endpoint("nbg-direct", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.Direct, health = EndpointHealth.Down)
        val nbgRelay = endpoint("nbg-relay", "Nuremberg", TransportProtocol.VlessReality, EndpointRouteClass.MskRelay)

        // Cold relay at 20ms entry estimates 20+45=65 against Helsinki's
        // honest 60 — the direct row wins.
        val directWins = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, nbgDirect, nbgRelay),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(helsinki.id to 60, nbgRelay.id to 20),
        )
        assertEquals(helsinki.id, directWins?.id)

        // Cold relay at 10ms entry estimates 55 — under Helsinki's 60 — so
        // the relay-carried row wins even without journal evidence.
        val relayWins = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, nbgDirect, nbgRelay),
            activeEndpointId = null,
            latencyByEndpointId = mapOf(helsinki.id to 60, nbgRelay.id to 10),
        )
        assertEquals(nbgDirect.id, relayWins?.id)
    }

    @Test
    fun automaticEuropeanExitKeepsTheIncumbentInsideTheHysteresisMargin() {
        val helsinki = endpoint("hel-direct", "Helsinki", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val frankfurt = endpoint("fra-direct", "Frankfurt", TransportProtocol.VlessReality, EndpointRouteClass.Direct)

        // Frankfurt's 50ms beats Helsinki's 60ms by only 10 — inside the
        // 15ms margin — so the connected incumbent keeps the selection.
        val kept = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, frankfurt),
            activeEndpointId = helsinki.id,
            latencyByEndpointId = mapOf(helsinki.id to 60, frankfurt.id to 50),
        )
        assertEquals(helsinki.id, kept?.id)

        // At 38ms the challenger clears the margin and takes over.
        val switched = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, frankfurt),
            activeEndpointId = helsinki.id,
            latencyByEndpointId = mapOf(helsinki.id to 60, frankfurt.id to 38),
        )
        assertEquals(frankfurt.id, switched?.id)
    }

    @Test
    fun automaticEuropeanExitWithZeroHysteresisFollowsTheStrictFastest() {
        // The manual tap on the automatic row resolves with a zero margin:
        // any strictly faster challenger must win — however small the delta —
        // because the user's explicit command is not noise the hysteresis
        // exists to damp. Exact ties still keep the incumbent, since switching
        // exits for zero measured gain would only cost a reconnect.
        val helsinki = endpoint("hel-direct", "Helsinki", TransportProtocol.VlessReality, EndpointRouteClass.Direct)
        val frankfurt = endpoint("fra-direct", "Frankfurt", TransportProtocol.VlessReality, EndpointRouteClass.Direct)

        val oneMillisecondWin = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(helsinki, frankfurt),
            activeEndpointId = helsinki.id,
            latencyByEndpointId = mapOf(helsinki.id to 60, frankfurt.id to 59),
            hysteresisMarginMs = 0,
        )
        assertEquals(frankfurt.id, oneMillisecondWin?.id,
            "a strict challenger wins by even a single millisecond at zero margin")

        // The challenger deliberately sorts first in the inventory: without
        // the zero-margin incumbent preference the tie would resolve to it by
        // iteration order, so this truly exercises the tie-keeping arithmetic.
        val exactTie = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = listOf(frankfurt, helsinki),
            activeEndpointId = helsinki.id,
            latencyByEndpointId = mapOf(helsinki.id to 60, frankfurt.id to 60),
            hysteresisMarginMs = 0,
        )
        assertEquals(helsinki.id, exactTie?.id,
            "an exact tie still keeps the incumbent — no pointless reconnect")
    }

    @Test
    fun fastestExitPrefersTheLaneWithTheBetterServerMeasuredLeg() {
        // Two Finland relay lanes, equal entry RTT: the server-measured
        // relay→exit leg decides — without it both fall back to the same cold
        // start penalty and the comparison is a coin toss.
        val nearLane = endpoint("relay-near", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 60)
        val farLane = endpoint("relay-far", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 250)
        val germany = endpoint("germany-relay", "Germany", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 70)
        val endpoints = listOf(nearLane, farLane, germany)
        val pings = mapOf("relay-near" to 20, "relay-far" to 20, "germany-relay" to 20)

        val visibleRows = TransportFailoverPolicy.visibleEndpoints(endpoints, null)
        assertEquals(2, visibleRows.size, "each logical exit renders one row")

        // the Finland row metric is the best variant's full path: 20+60=80
        val best = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = endpoints,
            activeEndpointId = null,
            latencyByEndpointId = pings,
        )
        assertEquals("Finland", best?.title, "80ms full path beats Germany's 90ms")
    }

    @Test
    fun laneDownVariantStepsAsideForTheHealthySibling() {
        val sickLane = endpoint("relay-sick", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 40, laneDown = true)
        val healthyLane = endpoint("relay-healthy", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 120)
        val endpoints = listOf(sickLane, healthyLane)
        val pings = mapOf("relay-sick" to 15, "relay-healthy" to 15)

        val best = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = endpoints,
            activeEndpointId = null,
            latencyByEndpointId = pings,
        )
        assertEquals("Finland", best?.title)
        // the row metric must come from the healthy lane: 15+120=135, not the sick 15+40=55
        val germany = endpoint("germany-relay", "Germany", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 100)
        val withChallenger = endpoints + germany
        val bestWithChallenger = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = withChallenger,
            activeEndpointId = null,
            latencyByEndpointId = pings + ("germany-relay" to 15),
        )
        assertEquals("Germany", bestWithChallenger?.title,
            "Germany 15+100=115 beats Finland's healthy-lane 135 — the sick lane's fake-fast 55 must not win")
    }

    @Test
    fun fullyLaneDownExitStepsAsideForAHealthyExit() {
        // Every Finland variant carries the server lane-down verdict: even if
        // its measured latency is better, the degraded exit must not beat the
        // healthy German path.
        val sickA = endpoint("fin-sick-a", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 20, laneDown = true)
        val sickB = endpoint("fin-sick-b", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 25, laneDown = true)
        val healthy = endpoint("ger-healthy", "Germany", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 200)
        val endpoints = listOf(sickA, sickB, healthy)
        val pings = mapOf("fin-sick-a" to 10, "fin-sick-b" to 10, "ger-healthy" to 10)

        val best = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = endpoints,
            activeEndpointId = null,
            latencyByEndpointId = pings,
        )
        assertEquals("Germany", best?.title,
            "Finland 10+20=30 is faster on paper but fully lane-down — Germany 210 wins")
    }

    @Test
    fun fullyLaneDownExitsStillServeWhenNothingHealthyRemains() {
        val sickFin = endpoint("fin-sick", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 20, laneDown = true)
        val sickGer = endpoint("ger-sick", "Germany", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 25, laneDown = true)
        val endpoints = listOf(sickFin, sickGer)

        val best = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = endpoints,
            activeEndpointId = null,
            latencyByEndpointId = mapOf("fin-sick" to 10, "ger-sick" to 10),
        )
        assertEquals("Finland", best?.title, "all-degraded fleet still compares by the honest metric")
    }

    @Test
    fun laneDownFallbackStillOutranksLocallyDownExits() {
        // Finland lane-down but reachable, Germany locally down: the degraded
        // lane wins the degraded-only fleet comparison, the dead exit does not
        // come back just because everything is degraded.
        val sickFin = endpoint("fin-sick", "Finland", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 20, laneDown = true)
        val deadGer = endpoint("ger-dead", "Germany", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, health = EndpointHealth.Down, laneConnectMs = 15,
            laneDown = true)
        val endpoints = listOf(sickFin, deadGer)

        val best = TransportFailoverPolicy.fastestEuropeanExit(
            endpoints = endpoints,
            activeEndpointId = null,
            latencyByEndpointId = mapOf("fin-sick" to 10, "ger-dead" to 10),
        )
        assertEquals("Finland", best?.title)
    }

    @Test
    fun logicalExitLatencyIsStableAcrossTheActiveRepresentative() {
        val direct = endpoint("nbg-direct", "Nuremberg", TransportProtocol.VlessReality,
            EndpointRouteClass.Direct, health = EndpointHealth.Down)
        val relay = endpoint("nbg-relay", "Nuremberg", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 35)
        val endpoints = listOf(direct, relay)
        val pings = mapOf(direct.id to 5, relay.id to 15)

        val disconnectedMetric = TransportFailoverPolicy.logicalExitLatencyMs(endpoints, direct, pings)
        val connectedMetric = TransportFailoverPolicy.logicalExitLatencyMs(endpoints, relay, pings)

        assertEquals(50, disconnectedMetric)
        assertEquals(50, connectedMetric,
            "the logical exit keeps its full-path metric when the relay becomes the active representative")
    }

    @Test
    fun userFacingLogicalLatencyDoesNotRenderTheColdStartPriorAsEvidence() {
        val relay = endpoint("hel-relay", "Helsinki", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay)
        val pings = mapOf(relay.id to 20)

        assertEquals(null, TransportFailoverPolicy.logicalExitLatencyMs(
            listOf(relay), relay, pings, useColdStartPrior = false))
        assertEquals(65, TransportFailoverPolicy.logicalExitLatencyMs(
            listOf(relay), relay, pings),
            "automatic selection still uses the conservative prior while telemetry is absent")
    }

    @Test
    fun logicalExitLatencyIgnoresTheFullHttpsProbeDuration() {
        val relay = endpoint("hel-relay", "Helsinki", TransportProtocol.VlessReality,
            EndpointRouteClass.MskRelay, laneConnectMs = 30)
        val inflatedLegacyProbe = relay.copy(laneLatencyMs = 220)
        val pings = mapOf(relay.id to 20)

        assertEquals(50, TransportFailoverPolicy.logicalExitLatencyMs(
            listOf(inflatedLegacyProbe), inflatedLegacyProbe, pings),
            "the multi-round-trip health probe must not inflate a user-facing ping")
    }

    private fun endpoint(
        id: String,
        title: String,
        protocol: TransportProtocol,
        routeClass: EndpointRouteClass = EndpointRouteClass.Unknown,
        security: String = "",
        transport: String = "",
        health: EndpointHealth = EndpointHealth.Unknown,
        laneConnectMs: Int? = null,
        laneDown: Boolean = false,
    ) = Endpoint(
        id = id,
        title = title,
        protocol = protocol,
        server = "vpn.example",
        port = 443,
        uuid = "11111111-2222-3333-4444-555555555555",
        security = security,
        transport = transport,
        routeClass = routeClass,
        health = health,
        laneConnectMs = laneConnectMs,
        laneDown = laneDown,
    )
}
