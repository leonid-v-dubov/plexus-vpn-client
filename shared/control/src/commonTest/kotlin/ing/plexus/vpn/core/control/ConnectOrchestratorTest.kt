package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectOrchestratorTest {
    private val network = "wifi:test"

    @Test
    fun connectPlanCostProfileReachesEndpointSelection() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay),
                preferredEndpointId = null,
                networkKey = "cellular:test;cc=ru",
                costProfile = TrafficCostProfile.ForeignTrafficSaving,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(
            listOf("preflight:relay", "start:relay", "verify:relay"),
            operations.calls,
        )
    }

    @Test
    fun connectTimeoutFailsOverToRelayBeforeRetryingDirect() = runTest {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(msk, direct), preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(msk.id, success.endpoint.id)
        assertEquals(2, success.attempts)
        assertEquals(
            listOf("preflight:direct", "preflight:msk", "start:msk", "verify:msk"),
            operations.calls.filter { it != "teardown" },
        )
        val failures = events.filterIsInstance<ConnectProgress.AttemptFailed>()
        assertEquals(ConnectFailureClass.ConnectTimeout, failures.first().failureClass)
        assertEquals(msk.id, failures.last().nextEndpoint?.id)
        assertEquals(1, health.recordFor(direct.id, network)?.connectAttempts(10)?.size)
    }

    @Test
    fun connectRetriesAreBreadthFirstAcrossPhysicalCandidates() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relayA = endpoint("relay-a", EndpointRouteClass.MskRelay, "relay-a", server = "relay-a.example")
        val relayB = endpoint("relay-b", EndpointRouteClass.MskRelay, "relay-b", server = "relay-b.example")
        val reserve = endpoint("awg", EndpointRouteClass.Unknown, "reserve", server = "awg.example", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
                relayA.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
                relayB.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
                reserve.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(relayB, reserve, direct, relayA),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relayA.id, success.endpoint.id)
        assertEquals(
            listOf(
                "preflight:direct", "preflight:relay-a", "preflight:relay-b", "preflight:awg",
                "preflight:direct", "preflight:relay-a",
            ),
            operations.calls.filter { it.startsWith("preflight:") },
        )
    }

    @Test
    fun verificationFailureOnDirectFailsOverWithoutSameEndpointRetry() = runTest {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(direct.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(msk, direct), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(msk.id, success.endpoint.id)
        assertEquals(2, success.attempts)
        assertEquals(1, operations.calls.count { it == "verify:direct" })
        assertEquals(ConnectFailureClass.TunnelVerification, health.recordFor(direct.id, network)?.lastFailureClass)
    }

    @Test
    fun preferredExitEndpointDoesNotPinATransportInsideTheSameExit() = runTest {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(msk, direct), preferredEndpointId = msk.id, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(direct.id, success.endpoint.id)
        assertEquals("preflight:direct", operations.calls.first())
    }

    @Test
    fun v4OnlyPlanNeverAttemptsTheV6Entry() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, "Finland", server = "v6.example", routeId = "reality-v6")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(v6, direct, relay),
                preferredEndpointId = null,
                networkKey = network,
                ipv6Available = false,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(direct.id, success.endpoint.id)
        assertFalse(operations.calls.any { it.endsWith(":${v6.id}") },
            "the plan capability must reach candidate ordering, not sit as unused metadata")
    }

    @Test
    fun pinnedV6EndpointDoesNotBypassTheV4OnlyCapabilityFilter() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, "Finland", server = "v6.example", routeId = "reality-v6")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(v6, direct),
                preferredEndpointId = null,
                networkKey = network,
                pinnedEndpointId = v6.id,
                ipv6Available = false,
            ),
            operations = operations,
        )

        assertIs<ConnectRunResult.Success>(result)
        assertEquals("preflight:direct", operations.calls.first())
        assertFalse(operations.calls.any { it.endsWith(":${v6.id}") })
    }

    @Test
    fun attemptsAreBoundedAcrossCandidates() = runTest {
        val endpoints = listOf(
            endpoint("msk", EndpointRouteClass.MskRelay, "Moscow"),
            endpoint("direct", EndpointRouteClass.Direct, "Finland"),
            endpoint("awg", EndpointRouteClass.Unknown, "Alternate", protocol = TransportProtocol.AmneziaWg),
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                "msk" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
                "direct" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
                "awg" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val events = mutableListOf<ConnectProgress>()
        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = endpoints, preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(6, failure.attempts)
        assertEquals(6, operations.calls.count { it.startsWith("preflight:") })
        val failures = events.filterIsInstance<ConnectProgress.AttemptFailed>()
        assertTrue(failures.first().continuesConnecting)
        assertFalse(failures.last().continuesConnecting)
    }

    @Test
    fun exhaustedAttemptBudgetEndsTheUserVisibleConnectEpisode() = runTest {
        val endpoints = listOf(
            endpoint("msk", EndpointRouteClass.MskRelay, "Moscow"),
            endpoint("direct", EndpointRouteClass.Direct, "Finland"),
            endpoint("awg", EndpointRouteClass.Unknown, "Alternate", protocol = TransportProtocol.AmneziaWg),
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                "msk" to mutableListOf(ConnectFailureClass.ConnectTimeout),
                "direct" to mutableListOf(ConnectFailureClass.ConnectTimeout),
                "awg" to mutableListOf(ConnectFailureClass.ConnectTimeout),
            ),
        )
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = endpoints,
                preferredEndpointId = null,
                networkKey = network,
                maxTotalAttempts = 2,
            ),
            operations = operations,
            emit = { events += it },
        )

        assertIs<ConnectRunResult.Failure>(result)
        val failures = events.filterIsInstance<ConnectProgress.AttemptFailed>()
        assertEquals(2, failures.size)
        assertTrue(failures.first().continuesConnecting)
        assertTrue(failures.last().nextEndpoint != null)
        assertFalse(failures.last().continuesConnecting)
    }

    @Test
    fun pinnedRecoveryEndpointIsAttemptedBeforeScoredFallbacks() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.Unknown, "Finland", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(primary, reserve),
                preferredEndpointId = reserve.id,
                pinnedEndpointId = primary.id,
                networkKey = network,
            ),
            operations = operations,
        )

        assertIs<ConnectRunResult.Success>(result)
        assertEquals("preflight:primary", operations.calls.first())
    }

    @Test
    fun pinnedRecoveryEndpointDoesNotConsumeASecondImmediateAttempt() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.Unknown, "Finland", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                primary.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(primary, reserve),
                preferredEndpointId = reserve.id,
                pinnedEndpointId = primary.id,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(reserve.id, success.endpoint.id)
        assertEquals(1, operations.calls.count { it == "preflight:primary" })
    }


    @Test
    fun pinnedEndpointIsNotRetriedAfterFallbacksAreExhausted() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.Unknown, "Finland", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                primary.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
                reserve.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(primary, reserve),
                preferredEndpointId = reserve.id,
                pinnedEndpointId = primary.id,
                networkKey = network,
            ),
            operations = operations,
        )

        assertIs<ConnectRunResult.Failure>(result)
        assertEquals(1, operations.calls.count { it == "preflight:primary" })
        assertEquals(2, operations.calls.count { it == "preflight:reserve" })
    }

    @Test
    fun pinnedRecoveryEndpointSurvivesTheScoredCandidateWindow() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.Unknown, "Finland", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(primary.id, network, ConnectFailureClass.ConnectTimeout)
        }
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(
            health,
            selectionConfig = EndpointSelectionPolicy.Config(baseCandidates = 1),
        ).connect(
            plan = ConnectPlan(
                endpoints = listOf(primary, reserve),
                preferredEndpointId = reserve.id,
                pinnedEndpointId = primary.id,
                networkKey = network,
            ),
            operations = operations,
        )

        assertIs<ConnectRunResult.Success>(result)
        assertEquals("preflight:primary", operations.calls.first())
    }

    @Test
    fun verificationFailureOnDirectTriesTheAlternateDecoyBeforeTheRelay() = runTest {
        // Same outer address as the direct decoys so the preflight race keeps
        // the original attempt order under test.
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "vpn.example")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, "Finland", routeId = "reality-ru")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(directRu.id, direct.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, directRu, relay),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(3, success.attempts)
        assertEquals(
            listOf(
                "preflight:direct-ru", "start:direct-ru", "verify:direct-ru",
                "preflight:direct", "start:direct", "verify:direct",
                "preflight:msk", "start:msk", "verify:msk",
            ),
            operations.calls.filter { it != "teardown" },
        )
    }

    @Test
    fun verificationFailureOnTcpRealityFallsForwardToXhttpRealityOnTheSameEntry() = runTest {
        val tcp = endpoint(
            "direct-tcp",
            EndpointRouteClass.Direct,
            "Finland",
            routeId = "reality-ru",
        )
        val xhttp = endpoint(
            "direct-xhttp",
            EndpointRouteClass.Direct,
            "Finland",
            routeId = "xhttp-reality",
            protocol = TransportProtocol.VlessXhttp,
            transport = "xhttp",
            security = "reality",
        )
        // Same outer address as the direct entries so the preflight race keeps
        // the original attempt order under test.
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "vpn.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(tcp.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(tcp, xhttp, relay),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(xhttp.id, success.endpoint.id)
        assertEquals(
            listOf(
                "preflight:direct-tcp", "start:direct-tcp", "verify:direct-tcp",
                "preflight:direct-xhttp", "start:direct-xhttp", "verify:direct-xhttp",
            ),
            operations.calls.filter { it != "teardown" },
        )
    }

    @Test
    fun verificationFailureOnRelayTriesTheSiblingRelayBeforeTheAlternateDecoy() = runTest {
        val relayA = endpoint("relay-a", EndpointRouteClass.MskRelay, "relay-aa", server = "relay-a.example")
        val relayAAlt = endpoint("relay-a-alt", EndpointRouteClass.MskRelay, "relay-ab", server = "relay-a.example")
        val relayB = endpoint("relay-b", EndpointRouteClass.MskRelay, "relay-b", server = "relay-b.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(relayA.id, relayAAlt.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(relayAAlt, relayB, relayA),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relayB.id, success.endpoint.id)
        assertEquals(2, success.attempts)
        assertEquals(
            listOf(
                "preflight:relay-a", "preflight:relay-b",
                "start:relay-a", "verify:relay-a",
                "start:relay-b", "verify:relay-b",
            ),
            operations.calls.filter { it != "teardown" },
        )
    }

    @Test
    fun verificationFailureOnEveryPhysicalRelayFallsBackToTheAlternateDecoy() = runTest {
        val relayA = endpoint("relay-a", EndpointRouteClass.MskRelay, "relay-aa", server = "relay-a.example")
        val relayAAlt = endpoint("relay-a-alt", EndpointRouteClass.MskRelay, "relay-ab", server = "relay-a.example")
        val relayB = endpoint("relay-b", EndpointRouteClass.MskRelay, "relay-b", server = "relay-b.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(relayA.id, relayB.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(relayAAlt, relayB, relayA),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relayAAlt.id, success.endpoint.id)
        assertEquals(3, success.attempts)
        assertEquals(
            listOf(
                "preflight:relay-a", "preflight:relay-b",
                "start:relay-a", "verify:relay-a",
                "start:relay-b", "verify:relay-b",
                "preflight:relay-a-alt", "start:relay-a-alt", "verify:relay-a-alt",
            ),
            operations.calls.filter { it != "teardown" },
        )
    }

    @Test
    fun relayDecoyRetriesCannotStarveTheReserveTransportBudget() = runTest {
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, "Finland", routeId = "reality-ru")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val relayA = endpoint("relay-a", EndpointRouteClass.MskRelay, "relay-aa", server = "relay-a.example")
        val relayAAlt = endpoint("relay-a-alt", EndpointRouteClass.MskRelay, "relay-ab", server = "relay-a.example")
        val relayB = endpoint("relay-b", EndpointRouteClass.MskRelay, "relay-b", server = "relay-b.example")
        val relayBAlt = endpoint("relay-b-alt", EndpointRouteClass.MskRelay, "relay-bb", server = "relay-b.example")
        val reserve = endpoint("awg", EndpointRouteClass.Unknown, "reserve", server = "awg.example", protocol = TransportProtocol.AmneziaWg)
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            verifyFailures = mutableSetOf(directRu.id, direct.id, relayA.id, relayAAlt.id, relayB.id, relayBAlt.id),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(relayAAlt, reserve, direct, relayBAlt, relayB, directRu, relayA),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(reserve.id, success.endpoint.id)
        assertEquals(ConnectPlan.DefaultMaxTotalAttempts, success.attempts)
        assertEquals(
            listOf(
                "preflight:direct-ru", "preflight:relay-a", "preflight:relay-b",
                "preflight:direct", "preflight:relay-a-alt", "preflight:awg",
            ),
            operations.calls.filter { it.startsWith("preflight:") },
        )
        assertEquals(0, operations.calls.count { it == "preflight:relay-b-alt" },
            "once the reserve would fall outside maxTotalAttempts, further same-host decoys are skipped")
    }

    @Test
    fun connectLevelFailureOnRelaySkipsTheSiblingDecoyOnTheSameRelay() = runTest {
        val relayA = endpoint("relay-a", EndpointRouteClass.MskRelay, "relay-aa", server = "relay-a.example")
        val relayAAlt = endpoint("relay-a-alt", EndpointRouteClass.MskRelay, "relay-ab", server = "relay-a.example")
        val relayB = endpoint("relay-b", EndpointRouteClass.MskRelay, "relay-b", server = "relay-b.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                relayA.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(relayAAlt, relayB, relayA),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relayB.id, success.endpoint.id)
        assertEquals(0, operations.calls.count { it == "preflight:relay-a-alt" },
            "a dead relay host:port must not be retried through another decoy")
    }

    @Test
    fun connectLevelFailureOnDirectSkipsTheSiblingDecoyOnTheSameAddress() = runTest {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, "Finland", routeId = "reality-ru")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                directRu.id to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, directRu, relay),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(0, operations.calls.count { it == "preflight:direct" },
            "a dead host:port must not be retried through the second decoy")
    }

    @Test
    fun networkUnreachableSweepFailsWithoutEndpointHealthEvidence() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(
                    ConnectFailureClass.NetworkUnreachable,
                    ConnectFailureClass.NetworkUnreachable,
                ),
                relay.id to mutableListOf(
                    ConnectFailureClass.NetworkUnreachable,
                    ConnectFailureClass.NetworkUnreachable,
                ),
            ),
        )
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        // The sweep still reports the honest failure outcome; only the durable
        // endpoint-health journal must stay free of local-routing noise.
        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(ConnectFailureClass.NetworkUnreachable, failure.failureClass)
        assertTrue(events.filterIsInstance<ConnectProgress.AttemptFailed>().isNotEmpty())
        assertNull(health.recordFor(direct.id, network))
        assertNull(health.recordFor(relay.id, network))
    }

    @Test
    fun classifierMapsHumanFailureFamilies() {
        assertEquals(ConnectFailureClass.ConnectRefused, ConnectFailureClassifier.classifyMessage("connection refused"))
        assertEquals(ConnectFailureClass.ConnectTimeout, ConnectFailureClassifier.classifyMessage("dial tcp: i/o timeout"))
        assertEquals(ConnectFailureClass.NetworkUnreachable, ConnectFailureClassifier.classifyMessage("network is unreachable"))
        assertEquals(ConnectFailureClass.TlsHandshake, ConnectFailureClassifier.classifyMessage("tls handshake failure"))
    }

    @Test
    fun wedgedEngineStartIsBoundedAndFailsOver() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(hangingStart = mutableSetOf(direct.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(
            ConnectFailureClass.EngineCrash,
            health.recordFor(direct.id, network)?.lastFailureClass,
        )
        assertTrue(operations.calls.count { it == "teardown" } >= 1)
    }

    @Test
    fun wedgedPreflightIsAbandonedByTheRaceAndFailsOver() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(hangingPreflight = mutableSetOf(direct.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        // The wedged path loses the race timebox and drops behind the relay;
        // it stays queued but is never reached once the relay connects.
        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(1, success.attempts)
        assertEquals(
            listOf("preflight:direct", "preflight:msk", "start:msk", "verify:msk"),
            operations.calls.filter { it != "teardown" },
        )
        assertNull(health.recordFor(direct.id, network)?.lastFailureClass)
    }

    @Test
    fun wedgedVerificationIsClassifiedAsTunnelVerification() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(hangingVerify = mutableSetOf(direct.id))

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(
            ConnectFailureClass.TunnelVerification,
            health.recordFor(direct.id, network)?.lastFailureClass,
        )
    }

    @Test
    fun totalConnectDeadlineDuringBackoffKeepsTheOriginalFailureOutcome() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        // Same outer address: a different physical candidate would skip the
        // backoff window this test exercises.
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "vpn.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectRefused),
            ),
        )
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay),
                preferredEndpointId = null,
                networkKey = network,
                totalConnectTimeoutMs = 50,
            ),
            operations = operations,
            emit = { events += it },
        )

        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(ConnectFailureClass.ConnectRefused, failure.failureClass)
        assertEquals(direct.id, failure.endpoint?.id)
        assertEquals(1, events.filterIsInstance<ConnectProgress.AttemptFailed>().size)
        assertEquals(
            ConnectFailureClass.ConnectRefused,
            health.recordFor(direct.id, network)?.lastFailureClass,
        )
    }

    @Test
    fun totalConnectDeadlineTerminatesAHangingSweepAsConnectTimeout() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(hangingVerify = mutableSetOf(direct.id))
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay),
                preferredEndpointId = null,
                networkKey = network,
                verificationTimeoutMs = 10_000,
                totalConnectTimeoutMs = 50,
            ),
            operations = operations,
            emit = { events += it },
        )

        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(ConnectFailureClass.ConnectTimeout, failure.failureClass)
        assertEquals(direct.id, failure.endpoint?.id)
        assertEquals(1, failure.attempts)
        // The race may probe the relay upfront, but it must never be attempted.
        assertTrue(operations.calls.none { it == "start:msk" || it == "verify:msk" })
        val failures = events.filterIsInstance<ConnectProgress.AttemptFailed>()
        assertEquals(1, failures.size)
        assertFalse(failures.single().continuesConnecting)
        assertEquals(
            ConnectFailureClass.ConnectTimeout,
            health.recordFor(direct.id, network)?.lastFailureClass,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun preflightRaceResolvesOnTheFirstSuccess() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val reserve = endpoint("xhttp", EndpointRouteClass.XhttpFallback, "Finland", server = "cdn.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightDelaysMs = mapOf(
                direct.id to 1_500,
                relay.id to 100,
                reserve.id to 200,
            ),
        )
        val events = mutableListOf<ConnectProgress>()
        var firstAttemptAtMs = -1L

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay, reserve),
                preferredEndpointId = null,
                networkKey = "wifi:test;cc=de",
            ),
            operations = operations,
            emit = {
                if (it is ConnectProgress.AttemptStarted && firstAttemptAtMs < 0) {
                    firstAttemptAtMs = currentTime
                }
                events += it
            },
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(relay.id, success.endpoint.id)
        assertEquals(1, success.attempts)
        // The race resolves on the first successful answer at ~100ms — the
        // slower 1500ms probe and the 2s timebox must not delay the sweep.
        assertEquals(100L, firstAttemptAtMs)
        val ordered = events.filterIsInstance<ConnectProgress.CandidatesOrdered>().single()
        // Only the answered winner is known at resolution; the still-unanswered
        // direct and reserve keep their ranked order behind it.
        assertEquals(listOf(relay.id, direct.id, reserve.id), ordered.endpoints.map { it.id })
        listOf(direct, relay, reserve).forEach { candidate ->
            assertEquals(
                1,
                operations.calls.count { it == "preflight:${candidate.id}" },
                "a raced preflight is consumed by the attempt, not repeated",
            )
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun raceWithoutSuccessWaitsTheTimeboxAndKeepsRankedOrder() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        // The relay probe never answers: the race can only resolve on a success
        // or a complete answer set, so the straggler gets the full timebox.
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectRefused),
            ),
            hangingPreflight = mutableSetOf(relay.id),
        )
        val events = mutableListOf<ConnectProgress>()
        var firstAttemptAtMs = -1L

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay),
                preferredEndpointId = null,
                networkKey = network,
            ),
            operations = operations,
            emit = {
                if (it is ConnectProgress.AttemptStarted && firstAttemptAtMs < 0) {
                    firstAttemptAtMs = currentTime
                }
                events += it
            },
        )

        // Nothing probed successfully and one probe never answered, so the
        // sweep only starts once the full 2s timebox expires and the ranked
        // order stands untouched.
        assertEquals(2_000L, firstAttemptAtMs)
        val ordered = events.filterIsInstance<ConnectProgress.CandidatesOrdered>().single()
        assertEquals(listOf(direct.id, relay.id), ordered.endpoints.map { it.id })
        // direct consumes its raced failure, relay's own preflight wedges and
        // is abandoned by the stage backstop, then direct's retry connects.
        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(direct.id, success.endpoint.id)
        assertEquals(3, success.attempts)
    }

    @Test
    fun raceFailureKeepsTheCandidateQueuedForARealAttempt() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
            ),
            verifyFailures = mutableSetOf(relay.id),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(direct.id, success.endpoint.id)
        assertEquals(3, success.attempts)
        assertEquals(
            listOf(
                "preflight:direct", "preflight:msk",
                "start:msk", "verify:msk",
                "preflight:direct", "start:direct", "verify:direct",
            ),
            operations.calls.filter { it != "teardown" },
        )
        assertEquals(ConnectFailureClass.ConnectTimeout, health.recordFor(direct.id, network)?.lastFailureClass)
    }

    @Test
    fun preflightRaceSpendsFromTheTotalConnectBudget() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(hangingPreflight = mutableSetOf(direct.id, relay.id))
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(
                endpoints = listOf(direct, relay),
                preferredEndpointId = null,
                networkKey = network,
                totalConnectTimeoutMs = 50,
            ),
            operations = operations,
            emit = { events += it },
        )

        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(0, failure.attempts)
        assertTrue(events.none { it is ConnectProgress.AttemptStarted })
    }

    @Test
    fun backoffIsSkippedForAPhysicallyDifferentNextCandidate() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(direct.id))
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, relay), preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        assertIs<ConnectRunResult.Success>(result)
        val backoffs = events.filterIsInstance<ConnectProgress.Backoff>()
        assertEquals(1, backoffs.size)
        assertEquals(0, backoffs.single().delayMs)
    }

    @Test
    fun backoffStillPacesASamePhysicalEndpointRetry() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                direct.id to mutableListOf(ConnectFailureClass.ConnectTimeout),
            ),
        )
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct), preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(2, success.attempts)
        val backoffs = events.filterIsInstance<ConnectProgress.Backoff>()
        assertEquals(1, backoffs.size)
        assertEquals(450, backoffs.single().delayMs)
    }

    @Test
    fun sameAddressDecoyFailoverKeepsTheBackoff() = runTest {
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, "Finland", routeId = "reality-ru")
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland", routeId = "reality")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(verifyFailures = mutableSetOf(directRu.id))
        val events = mutableListOf<ConnectProgress>()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(direct, directRu), preferredEndpointId = null, networkKey = network),
            operations = operations,
            emit = { events += it },
        )

        assertIs<ConnectRunResult.Success>(result)
        val backoffs = events.filterIsInstance<ConnectProgress.Backoff>()
        assertEquals(1, backoffs.size)
        assertEquals(450, backoffs.single().delayMs)
        assertEquals(direct.id, backoffs.single().nextEndpoint?.id)
    }

    @Test
    fun nonProbeableCandidatesStayOutOfThePreflightRace() = runTest {
        val direct = endpoint("direct", EndpointRouteClass.Direct, "Finland")
        val vkturn = endpoint(
            "exit:vkturn@turn",
            EndpointRouteClass.Unknown,
            "Finland",
            server = "",
            protocol = TransportProtocol.AmneziaWg,
            port = 0,
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations()

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = listOf(vkturn, direct), preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val success = assertIs<ConnectRunResult.Success>(result)
        assertEquals(direct.id, success.endpoint.id)
        assertFalse(
            operations.calls.any { it.endsWith(":${vkturn.id}") },
            "an AmneziaWg candidate has no TCP preflight and stays out of the race",
        )
    }

    @Test
    fun backoffIsExponentialAndCapped() {
        val backoff = BackoffPolicy(initialMs = 450, multiplier = 2.0, maxMs = 4_000)
        assertEquals(0, backoff.delayMs(0))
        assertEquals(450, backoff.delayMs(1))
        assertEquals(900, backoff.delayMs(2))
        assertEquals(1_800, backoff.delayMs(3))
        assertEquals(3_600, backoff.delayMs(4))
        assertEquals(4_000, backoff.delayMs(5))
        assertEquals(4_000, backoff.delayMs(8))
    }

    @Test
    fun reconnectBackoffIsCappedAndThresholdIsExplicit() {
        assertEquals(false, ReconnectPolicy.shouldReconnect(1))
        assertEquals(true, ReconnectPolicy.shouldReconnect(2))
        assertEquals(1_000, ReconnectPolicy.backoffMs(1))
        assertEquals(2_000, ReconnectPolicy.backoffMs(2))
        assertEquals(15_000, ReconnectPolicy.backoffMs(10))
    }

    private fun endpoint(
        id: String,
        routeClass: EndpointRouteClass,
        title: String,
        server: String = "vpn.example",
        routeId: String? = null,
        protocol: TransportProtocol = TransportProtocol.VlessReality,
        transport: String = if (protocol == TransportProtocol.VlessXhttp) "xhttp" else "tcp",
        security: String = if (protocol == TransportProtocol.VlessXhttp) "tls" else "reality",
        port: Int = 443,
    ) = Endpoint(
        id = id,
        title = title,
        protocol = protocol,
        server = server,
        port = port,
        uuid = "11111111-2222-3333-4444-555555555555",
        security = security,
        transport = transport,
        routeClass = routeClass,
        routeId = routeId,
    )
}

private class FakeTunnelOperations(
    private val preflightFailures: MutableMap<String, MutableList<ConnectFailureClass>> = mutableMapOf(),
    private val verifyFailures: MutableSet<String> = mutableSetOf(),
    private val hangingPreflight: MutableSet<String> = mutableSetOf(),
    private val hangingStart: MutableSet<String> = mutableSetOf(),
    private val hangingVerify: MutableSet<String> = mutableSetOf(),
    private val preflightDelaysMs: Map<String, Long> = emptyMap(),
) : TunnelOperations {
    val calls = mutableListOf<String>()

    override suspend fun preflightConnect(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "preflight:${endpoint.id}"
        if (endpoint.id in hangingPreflight) awaitCancellation()
        preflightDelaysMs[endpoint.id]?.let { delay(it) }
        val failures = preflightFailures[endpoint.id]
        val failure = failures?.removeFirstOrNull()
        return if (failure == null) StageResult(true) else StageResult(false, failure)
    }

    override suspend fun startTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "start:${endpoint.id}"
        if (endpoint.id in hangingStart) awaitCancellation()
        return StageResult(true)
    }

    override suspend fun verifyTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "verify:${endpoint.id}"
        if (endpoint.id in hangingVerify) awaitCancellation()
        return if (endpoint.id in verifyFailures) {
            StageResult(false, ConnectFailureClass.TunnelVerification)
        } else {
            StageResult(true, latencyMs = 120)
        }
    }

    override suspend fun teardownTunnel() {
        calls += "teardown"
    }
}
