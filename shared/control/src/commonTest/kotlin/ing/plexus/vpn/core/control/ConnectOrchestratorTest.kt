package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ConnectOrchestratorTest {
    private val network = "wifi:test"

    @Test
    fun connectTimeoutRetriesDirectThenFailsOverToRelay() = runTest {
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
        assertEquals(3, success.attempts)
        assertEquals(
            listOf("preflight:direct", "preflight:direct", "preflight:msk", "start:msk", "verify:msk"),
            operations.calls.filter { it != "teardown" },
        )
        val failures = events.filterIsInstance<ConnectProgress.AttemptFailed>()
        assertEquals(ConnectFailureClass.ConnectTimeout, failures.first().failureClass)
        assertEquals(msk.id, failures.last().nextEndpoint?.id)
        assertEquals(2, health.recordFor(direct.id, network)?.connectAttempts(10)?.size)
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
    fun attemptsAreBoundedAcrossCandidates() = runTest {
        val endpoints = listOf(
            endpoint("msk", EndpointRouteClass.MskRelay, "Moscow"),
            endpoint("direct", EndpointRouteClass.Direct, "Finland"),
            endpoint("xhttp", EndpointRouteClass.XhttpFallback, "Alternate"),
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        val operations = FakeTunnelOperations(
            preflightFailures = mutableMapOf(
                "msk" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
                "direct" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
                "xhttp" to mutableListOf(ConnectFailureClass.ConnectTimeout, ConnectFailureClass.ConnectTimeout),
            ),
        )

        val result = ConnectOrchestrator(health).connect(
            plan = ConnectPlan(endpoints = endpoints, preferredEndpointId = null, networkKey = network),
            operations = operations,
        )

        val failure = assertIs<ConnectRunResult.Failure>(result)
        assertEquals(6, failure.attempts)
        assertEquals(6, operations.calls.count { it.startsWith("preflight:") })
    }

    @Test
    fun pinnedRecoveryEndpointIsAttemptedBeforeScoredFallbacks() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.XhttpFallback, "Finland")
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
        val reserve = endpoint("reserve", EndpointRouteClass.XhttpFallback, "Finland")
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
    fun pinnedRecoveryEndpointSurvivesTheScoredCandidateWindow() = runTest {
        val primary = endpoint("primary", EndpointRouteClass.Direct, "Finland")
        val reserve = endpoint("reserve", EndpointRouteClass.XhttpFallback, "Finland")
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
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, "Finland", server = "relay.example")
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
    fun classifierMapsHumanFailureFamilies() {
        assertEquals(ConnectFailureClass.ConnectRefused, ConnectFailureClassifier.classifyMessage("connection refused"))
        assertEquals(ConnectFailureClass.ConnectTimeout, ConnectFailureClassifier.classifyMessage("dial tcp: i/o timeout"))
        assertEquals(ConnectFailureClass.NetworkUnreachable, ConnectFailureClassifier.classifyMessage("network is unreachable"))
        assertEquals(ConnectFailureClass.TlsHandshake, ConnectFailureClassifier.classifyMessage("tls handshake failure"))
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
    ) = Endpoint(
        id = id,
        title = title,
        protocol = TransportProtocol.VlessReality,
        server = server,
        port = 443,
        uuid = "11111111-2222-3333-4444-555555555555",
        routeClass = routeClass,
        routeId = routeId,
    )
}

private class FakeTunnelOperations(
    private val preflightFailures: MutableMap<String, MutableList<ConnectFailureClass>> = mutableMapOf(),
    private val verifyFailures: MutableSet<String> = mutableSetOf(),
) : TunnelOperations {
    val calls = mutableListOf<String>()

    override suspend fun preflightConnect(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "preflight:${endpoint.id}"
        val failures = preflightFailures[endpoint.id]
        val failure = failures?.removeFirstOrNull()
        return if (failure == null) StageResult(true) else StageResult(false, failure)
    }

    override suspend fun startTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "start:${endpoint.id}"
        return StageResult(true)
    }

    override suspend fun verifyTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult {
        calls += "verify:${endpoint.id}"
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
