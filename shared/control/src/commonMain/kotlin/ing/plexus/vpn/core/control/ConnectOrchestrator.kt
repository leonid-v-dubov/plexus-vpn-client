package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

data class StageResult(
    val success: Boolean,
    val failureClass: ConnectFailureClass? = null,
    val latencyMs: Long? = null,
)

/** Platform tunnel execution port. Implementations own VpnService/wintun/engine
 * mechanics; the orchestrator only sees stage outcomes and never engine or UI types. */
interface TunnelOperations {
    suspend fun preflightConnect(endpoint: Endpoint, timeoutMs: Long): StageResult
    suspend fun startTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult
    suspend fun verifyTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult
    suspend fun teardownTunnel()
}

data class ConnectPlan(
    val endpoints: List<Endpoint>,
    val preferredEndpointId: String?,
    val networkKey: String,
    val currentEndpointId: String? = null,
    val ignoreCurrentStickiness: Boolean = false,
    val selectionTiebreakSalt: String? = null,
    /** Dormant stage-1 cost posture. No production settings surface sets this
     * yet; the default keeps the connect path byte-for-byte in
     * ConnectivityFirst while tests can exercise the pure saving policy. */
    val costProfile: TrafficCostProfile = TrafficCostProfile.ConnectivityFirst,
    val pinnedEndpointId: String? = null,
    val maxTotalAttempts: Int = DefaultMaxTotalAttempts,
    val maxAttemptsPerEndpoint: Int = DefaultMaxAttemptsPerEndpoint,
    val preflightTimeoutMs: Long = 2_000,
    val tunnelStartTimeoutMs: Long = 7_000,
    val verificationTimeoutMs: Long = 9_000,
    /** Hard budget for the whole candidate sweep. Per-stage ceilings prevent
     * one operation from consuming the plan, but without this outer deadline a
     * long inventory can still multiply them into minutes of user-visible
     * outage. A non-positive value disables the sweep deadline for tests. */
    val totalConnectTimeoutMs: Long = DefaultTotalConnectTimeoutMs,
    /** Whether the underlying network currently owns a global IPv6 address.
     * Null preserves legacy/subscription-only behavior for platforms that do
     * not report network-family capability; false removes v6-only routes
     * before they can consume connect attempts. */
    val ipv6Available: Boolean? = null,
) {
    companion object {
        const val DefaultMaxTotalAttempts = 6
        const val DefaultMaxAttemptsPerEndpoint = 2
        const val DefaultTotalConnectTimeoutMs = 90_000L
    }
}

class BackoffPolicy(
    private val initialMs: Long = 450,
    private val multiplier: Double = 2.0,
    private val maxMs: Long = 4_000,
) {
    fun delayMs(retryIndex: Int): Long {
        if (retryIndex <= 0) return 0
        var value = initialMs.toDouble()
        repeat(retryIndex - 1) { value *= multiplier }
        return minOf(maxMs, value.toLong())
    }
}

sealed interface ConnectProgress {
    data class CandidatesOrdered(val endpoints: List<Endpoint>) : ConnectProgress
    data class AttemptStarted(
        val endpoint: Endpoint,
        val attemptNumber: Int,
        val maxAttempts: Int,
        val retryOfEndpoint: Boolean,
    ) : ConnectProgress
    data class AttemptFailed(
        val endpoint: Endpoint,
        val failureClass: ConnectFailureClass,
        val nextEndpoint: Endpoint?,
        /** Whether the orchestrator will really consume that next candidate.
         *  A queued candidate alone is not enough: the total attempt budget may
         *  already be exhausted, and treating that as ongoing user intent would
         *  leak an unclosed availability outage segment. */
        val continuesConnecting: Boolean,
    ) : ConnectProgress
    data class Backoff(val delayMs: Long, val nextEndpoint: Endpoint?) : ConnectProgress
    data class AttemptSucceeded(val endpoint: Endpoint, val latencyMs: Long?) : ConnectProgress
}

sealed interface ConnectRunResult {
    data class Success(
        val endpoint: Endpoint,
        val latencyMs: Long?,
        val attempts: Int,
    ) : ConnectRunResult

    data class Failure(
        val failureClass: ConnectFailureClass,
        val endpoint: Endpoint?,
        val attempts: Int,
    ) : ConnectRunResult

    data object NoEndpoints : ConnectRunResult
}

class ConnectOrchestrator(
    private val health: EndpointHealthRepository,
    private val selectionPolicy: EndpointSelectionPolicy = EndpointSelectionPolicy,
    private val selectionConfig: EndpointSelectionPolicy.Config = EndpointSelectionPolicy.Config(),
    private val backoffPolicy: BackoffPolicy = BackoffPolicy(),
) {
    suspend fun connect(
        plan: ConnectPlan,
        operations: TunnelOperations,
        emit: suspend (ConnectProgress) -> Unit = {},
    ): ConnectRunResult {
        // The caller's explicit choice pins the exit before this orchestrator is
        // invoked. Inside that same-exit candidate universe transport selection is
        // automatic: the preferred technical endpoint must not receive a manual
        // bonus that would defeat direct-vs-relay health convergence.
        // Throughput evidence can be written both by this service monitor and
        // by the explicit speedtest UI path. Reload the durable journal before
        // ordering so a long-lived monitor never ranks from stale memory.
        health.reloadFromStore()
        val ranked = selectionPolicy.rank(
            endpoints = plan.endpoints,
            records = health.all(),
            preferredEndpointId = null,
            networkKey = plan.networkKey,
            currentEndpointId = plan.currentEndpointId,
            ignoreCurrentStickiness = plan.ignoreCurrentStickiness,
            config = selectionConfig,
            tiebreakSalt = plan.selectionTiebreakSalt,
            nowEpochSeconds = health.currentEpochSeconds(),
            ipv6Available = plan.ipv6Available,
            costProfile = plan.costProfile,
        ).map { it.endpoint }
        val candidates = if (plan.pinnedEndpointId == null) {
            ranked
        } else {
            val pinned = (ranked.firstOrNull { it.id == plan.pinnedEndpointId }
                ?: plan.endpoints.firstOrNull { it.id == plan.pinnedEndpointId })
                ?.takeIf { pinnedEndpointCapabilityAllows(it, plan) }
            if (pinned == null) ranked else listOf(pinned) + ranked.filter { it.id != plan.pinnedEndpointId }
        }
        if (candidates.isEmpty()) return ConnectRunResult.NoEndpoints
        val queue = candidates.toMutableList()

        // Per-run cache of preflight outcomes measured by the candidate race,
        // keyed by endpoint id and consumed once by the first attempt of that
        // endpoint. Race failures are trusted rather than re-probed: the race
        // already paid for the evidence an immediate sequential preflight would
        // re-collect on the same host:port, so re-running it would only burn
        // total connect budget. A breadth-first second attempt of the same
        // endpoint re-preflights normally because the cache entry is consumed.
        val racedPreflights = mutableMapOf<String, StageResult>()

        var attempts = 0
        var lastFailureClass = ConnectFailureClass.Unknown
        var lastFailureEndpoint: Endpoint? = null
        var backoffIndex = 0
        val attemptedEndpointIds = mutableSetOf<String>()

        var candidateIndex = 0
        var attemptInFlightEndpoint: Endpoint? = null
        val attemptCountByEndpoint = mutableMapOf<String, Int>()

        suspend fun runConnectLoop(raceChannel: Channel<Pair<Endpoint, StageResult>>): ConnectRunResult {
            while (candidateIndex < queue.size && attempts < plan.maxTotalAttempts) {
                val endpoint = queue[candidateIndex]
                attemptedEndpointIds += endpoint.id
                val endpointAttempt = (attemptCountByEndpoint[endpoint.id] ?: 0) + 1
                attemptCountByEndpoint[endpoint.id] = endpointAttempt
                attempts++
                emit(
                    ConnectProgress.AttemptStarted(
                        endpoint = endpoint,
                        attemptNumber = attempts,
                        maxAttempts = plan.maxTotalAttempts,
                        retryOfEndpoint = endpointAttempt > 1,
                    ),
                )
                attemptInFlightEndpoint = endpoint
                // Race probes still in flight after an early resolution keep
                // answering during the sweep; drain whatever has landed so a
                // later attempt of that endpoint skips a probe the race
                // already measured. An endpoint whose attempt starts before
                // its probe answers simply re-preflights — cache-miss
                // semantics.
                while (true) {
                    val arrived = raceChannel.tryReceive().getOrNull() ?: break
                    racedPreflights[arrived.first.id] = arrived.second
                }
                val outcome = runAttempt(endpoint, plan, operations, racedPreflights.remove(endpoint.id))
                attemptInFlightEndpoint = null
                if (outcome.failureClass == null) {
                    emit(ConnectProgress.AttemptSucceeded(endpoint, outcome.latencyMs))
                    return ConnectRunResult.Success(endpoint, outcome.latencyMs, attempts)
                }
                val failure = outcome.failureClass
                lastFailureClass = failure
                lastFailureEndpoint = endpoint
                health.recordConnectFailure(endpoint.id, plan.networkKey, failure)
                val endpointAttemptLimit = if (endpoint.id == plan.pinnedEndpointId) 1 else plan.maxAttemptsPerEndpoint
                val canRetryEndpointLater = failure.isRetryableConnectLevel() &&
                    endpointAttempt < endpointAttemptLimit &&
                    attempts < plan.maxTotalAttempts
                if (canRetryEndpointLater &&
                    (candidateIndex + 1 until queue.size).none { queue[it].id == endpoint.id }
                ) {
                    // Breadth-first retry: a transient connect failure earns one later
                    // retry, but sibling physical paths get their first attempt before
                    // the client burns a second timeout on the same outer address.
                    queue.add(endpoint)
                }
                if (!canRetryEndpointLater && failure in DECOY_RETRY_FAILURES) {
                    alternateDecoy(endpoint, plan.endpoints, attemptedEndpointIds, queue, candidateIndex)?.let { sibling ->
                        val insertionIndex = alternateInsertionIndex(endpoint, queue, candidateIndex)
                        if (reserveStaysWithinBudget(queue, insertionIndex, candidateIndex, attempts, plan.maxTotalAttempts)) {
                            queue.add(insertionIndex, sibling)
                        }
                    }
                }
                val nextEndpoint = queue.getOrNull(candidateIndex + 1)
                val continuesConnecting = nextEndpoint != null && attempts < plan.maxTotalAttempts
                emit(ConnectProgress.AttemptFailed(endpoint, failure, nextEndpoint, continuesConnecting))
                if (continuesConnecting) {
                    // continuesConnecting already implies a queued candidate;
                    // the local capture makes that contract explicit instead of
                    // relying on smart-cast propagation through the boolean.
                    val next = checkNotNull(nextEndpoint)
                    // Backoff rate-limits retries of the same dead physical
                    // address. Moving to a different server:port is already the
                    // failover response, so a physically different next
                    // candidate proceeds immediately.
                    val samePhysicalEndpoint = endpoint.server.isNotBlank() &&
                        next.server.equals(endpoint.server, ignoreCase = true) &&
                        next.port == endpoint.port
                    if (samePhysicalEndpoint) {
                        backoffIndex++
                        val delayMs = backoffPolicy.delayMs(backoffIndex)
                        emit(ConnectProgress.Backoff(delayMs, next))
                        if (delayMs > 0) delay(delayMs)
                    } else {
                        emit(ConnectProgress.Backoff(0, next))
                    }
                }
                candidateIndex++
            }
            return ConnectRunResult.Failure(lastFailureClass, lastFailureEndpoint, attempts)
        }

        /** Concurrently TCP-preflights the leading candidates through the same
         * [TunnelOperations.preflightConnect] port, so platform semantics
         * (socket protect, hard budget) are preserved. The race resolves on the
         * FIRST successful answer: most connects succeed on the first attempt,
         * so the sweep must never wait for slower probes once a working
         * endpoint is known. The winner goes first; every other candidate keeps
         * its ranked order because an unanswered or failed probe is weak
         * evidence, not proof. If nothing probes successfully the race waits
         * until every probe has answered or the timebox expires — mass
         * preflight failure correlates with network outage or blocking, where
         * serial probing would cost even more — and the ranked order stands. Probes are launched in [probeScope], which outlives the
         * early resolution so late answers still land on [raceChannel] and seed
         * [racedPreflights] through the loop's drain; [runSweep] cancels the
         * scope when the run ends so a straggler can never leak past it.
         * A pinned recovery endpoint keeps its head slot regardless of the
         * race outcome. The timebox is part of the sweep and counts against
         * [ConnectPlan.totalConnectTimeoutMs]; like the per-stage backstop it
         * can only abandon, not interrupt, a wedged blocking implementation. */
        suspend fun runPreflightRace(
            probeScope: CoroutineScope,
            raceChannel: Channel<Pair<Endpoint, StageResult>>,
        ) {
            val raceable = candidates
                .take(PreflightRaceSize)
                .filter { it.protocol != TransportProtocol.AmneziaWg }
                .filter { it.server.isNotBlank() && it.port in 1..65535 }
                .distinctBy { it.server.lowercase() to it.port }
            if (raceable.isEmpty()) return
            val timeboxMs = minOf(plan.preflightTimeoutMs, PreflightRaceTimeboxMs).coerceAtLeast(1L)
            raceable.forEach { endpoint ->
                probeScope.launch {
                    val result = try {
                        operations.preflightConnect(endpoint, timeboxMs)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        StageResult(false, ConnectFailureClass.Unknown)
                    }
                    raceChannel.send(endpoint to result)
                }
            }
            val answered = mutableListOf<Pair<Endpoint, StageResult>>()
            val sawSuccess = withTimeoutOrNull(timeboxMs) {
                var success = false
                while (answered.size < raceable.size && !success) {
                    val result = raceChannel.receive()
                    answered += result
                    success = result.second.success
                }
                success
            } ?: false
            answered.forEach { (endpoint, result) -> racedPreflights[endpoint.id] = result }
            if (!sawSuccess) return
            val winnerOrder = answered
                .filter { it.second.success }
                .mapIndexed { index, pair -> pair.first.id to index }
                .toMap()
            val pinnedHead = if (plan.pinnedEndpointId != null) queue.take(1) else emptyList()
            val tail = queue.drop(pinnedHead.size)
                .sortedBy { winnerOrder[it.id] ?: Int.MAX_VALUE }
            queue.clear()
            queue.addAll(pinnedHead)
            queue.addAll(tail)
        }

        suspend fun runSweep(): ConnectRunResult {
            // Probe coroutines ride a supervisor scope parented to this run:
            // an early-resolved race lets them keep answering into the channel
            // during the sweep, and the scope is cancelled when the run ends so
            // no late probe can leak past it.
            val probeScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
            val raceChannel = Channel<Pair<Endpoint, StageResult>>(capacity = PreflightRaceSize)
            try {
                runPreflightRace(probeScope, raceChannel)
                emit(ConnectProgress.CandidatesOrdered(queue.toList()))
                return runConnectLoop(raceChannel)
            } finally {
                probeScope.cancel()
            }
        }
        val loopResult: ConnectRunResult? = if (plan.totalConnectTimeoutMs > 0) {
            withTimeoutOrNull(plan.totalConnectTimeoutMs) { runSweep() }
        } else {
            runSweep()
        }
        if (loopResult != null) return loopResult

        // The total deadline is itself a terminal connect outcome while a
        // candidate is in flight: without a final progress event the service
        // would leave the outage segment and user-visible connecting state open
        // even though this run is over. A deadline that merely expired during
        // backoff instead keeps the already reported failure — emitting a
        // synthetic second failure there would double-count the same attempt.
        val inFlightTimeoutEndpoint = attemptInFlightEndpoint
        if (inFlightTimeoutEndpoint == null) {
            return ConnectRunResult.Failure(lastFailureClass, lastFailureEndpoint, attempts)
        }
        health.recordConnectFailure(inFlightTimeoutEndpoint.id, plan.networkKey, ConnectFailureClass.ConnectTimeout)
        emit(
            ConnectProgress.AttemptFailed(
                endpoint = inFlightTimeoutEndpoint,
                failureClass = ConnectFailureClass.ConnectTimeout,
                nextEndpoint = null,
                continuesConnecting = false,
            ),
        )
        return ConnectRunResult.Failure(ConnectFailureClass.ConnectTimeout, inFlightTimeoutEndpoint, attempts)
    }

    private fun pinnedEndpointCapabilityAllows(endpoint: Endpoint, plan: ConnectPlan): Boolean =
        plan.ipv6Available != false || endpoint.routeId != EndpointSelectionPolicy.DIRECT_IPV6_ROUTE_ID

    private companion object {
        /** Grace interval beyond a stage's own timeout after which the
         * orchestrator stops waiting for a wedged implementation. */
        const val StageBackstopGraceMs = 2_000L

        /** How many leading candidates the preflight race probes concurrently. */
        const val PreflightRaceSize = 3

        /** Hard wall-clock cap for the whole preflight race. */
        const val PreflightRaceTimeboxMs = 2_000L

        /** Failures where the TCP path clearly came up but the tunnel did not —
         * exactly the signature of a burned decoy rather than a dead host. A
         * connect-level failure instead means the host:port itself is unreachable,
         * and the sibling decoy on the same address would waste seconds. */
        val DECOY_RETRY_FAILURES = setOf(
            ConnectFailureClass.TunnelVerification,
            ConnectFailureClass.TlsHandshake,
        )
    }

    /** Relay decoys are refinements of one physical path, so independent
     * sibling relays keep their seats first: the alternate is inserted after
     * the contiguous relay group but before the reserve. The final budget
     * guard is what makes that layering hard rather than cosmetic — a chain
     * of burned decoys must never push the reserve transport outside
     * maxTotalAttempts. */
    private fun alternateInsertionIndex(
        endpoint: Endpoint,
        queue: List<Endpoint>,
        candidateIndex: Int,
    ): Int {
        if (endpoint.routeClass != EndpointRouteClass.MskRelay) return candidateIndex + 1
        var index = candidateIndex + 1
        while (index < queue.size && queue[index].routeClass == EndpointRouteClass.MskRelay) {
            index++
        }
        return index
    }

    private fun reserveStaysWithinBudget(
        queue: List<Endpoint>,
        insertionIndex: Int,
        candidateIndex: Int,
        attempts: Int,
        maxTotalAttempts: Int,
    ): Boolean {
        val reserveIndex = (candidateIndex + 1 until queue.size)
            .firstOrNull { TransportFailoverPolicy.isReserveTransport(queue[it]) }
            ?: return true
        val shiftedReserveIndex = if (insertionIndex <= reserveIndex) reserveIndex + 1 else reserveIndex
        val projectedAttempt = attempts + (shiftedReserveIndex - candidateIndex)
        return projectedAttempt <= maxTotalAttempts
    }

    /** Another camouflage or transport variant of the same physical path:
     * same outer server:port, different endpoint identity, never tried in this
     * run. The selection policy drops such siblings from the ranked window so
     * they cannot starve independent physical paths; this is the single
     * controlled re-entry point for them. */
    private fun alternateDecoy(
        endpoint: Endpoint,
        allEndpoints: List<Endpoint>,
        attemptedEndpointIds: Set<String>,
        queue: List<Endpoint>,
        candidateIndex: Int,
    ): Endpoint? {
        if (endpoint.routeClass != EndpointRouteClass.Direct && endpoint.routeClass != EndpointRouteClass.MskRelay) {
            return null
        }
        val alternates = allEndpoints.filter { candidate ->
            candidate.id != endpoint.id &&
                candidate.routeClass == endpoint.routeClass &&
                candidate.server.equals(endpoint.server, ignoreCase = true) &&
                candidate.port == endpoint.port &&
                candidate.id !in attemptedEndpointIds &&
                (candidateIndex + 1 until queue.size).none { queue[it].id == candidate.id }
        }
        // Same-transport decoys answer the classic burned-SNI case first. Once
        // they are exhausted, a different transport on the same outer endpoint —
        // especially xhttp-reality behind one reality listener — is the useful
        // transport-shape alternative rather than a duplicate connect probe.
        return alternates.firstOrNull { candidate ->
            candidate.transport.equals(endpoint.transport, ignoreCase = true) &&
                candidate.security.equals(endpoint.security, ignoreCase = true)
        } ?: alternates.firstOrNull()
    }

    private data class AttemptOutcome(
        val failureClass: ConnectFailureClass?,
        val latencyMs: Long? = null,
    )

    private suspend fun runAttempt(
        endpoint: Endpoint,
        plan: ConnectPlan,
        operations: TunnelOperations,
        racedPreflight: StageResult?,
    ): AttemptOutcome {
        try {
            val preflight = racedPreflight ?: withStageBackstop(plan.preflightTimeoutMs) {
                operations.preflightConnect(endpoint, plan.preflightTimeoutMs)
            }
            if (preflight == null || !preflight.success) {
                operations.teardownTunnel()
                return AttemptOutcome(preflight?.failureClass ?: ConnectFailureClass.ConnectTimeout)
            }
            val started = withStageBackstop(plan.tunnelStartTimeoutMs) {
                operations.startTunnel(endpoint, plan.tunnelStartTimeoutMs)
            }
            if (started == null || !started.success) {
                operations.teardownTunnel()
                return AttemptOutcome(started?.failureClass ?: ConnectFailureClass.EngineCrash)
            }
            val verified = withStageBackstop(plan.verificationTimeoutMs) {
                operations.verifyTunnel(endpoint, plan.verificationTimeoutMs)
            }
            if (verified == null || !verified.success) {
                operations.teardownTunnel()
                return AttemptOutcome(verified?.failureClass ?: ConnectFailureClass.TunnelVerification)
            }
            health.recordConnectSuccess(endpoint.id, plan.networkKey, verified.latencyMs)
            return AttemptOutcome(null, verified.latencyMs)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { operations.teardownTunnel() }
            throw cancelled
        } catch (_: Throwable) {
            operations.teardownTunnel()
            return AttemptOutcome(ConnectFailureClass.Unknown)
        }
    }

    /** Backstop around one tunnel-operation stage. Implementations receive the
     * stage timeout and are expected to honor it themselves, but a wedged
     * engine call (a blocking native start that never returns) must not stall
     * the whole connect loop: the backstop fires one grace interval after the
     * stage's own deadline, so a well-behaved implementation always reports
     * its own outcome first and only a genuine wedge is classified here.
     * Null means the stage never answered inside its budget. Cancellation of
     * the enclosing coroutine still propagates — the backstop never swallows
     * it — but the wedged blocking thread itself is not interruptible, which
     * is exactly why the budget exists. */
    private suspend fun withStageBackstop(
        timeoutMs: Long,
        stage: suspend () -> StageResult,
    ): StageResult? = withTimeoutOrNull(timeoutMs + StageBackstopGraceMs) { stage() }
}

data class ReconnectConfig(
    val verificationFailureThreshold: Int = 2,
    val initialBackoffMs: Long = 1_000,
    val maxBackoffMs: Long = 15_000,
)

object ReconnectPolicy {
    fun backoffMs(round: Int, config: ReconnectConfig = ReconnectConfig()): Long {
        if (round <= 0) return 0
        var value = config.initialBackoffMs.toDouble()
        repeat(round - 1) { value *= 2.0 }
        return minOf(config.maxBackoffMs, value.toLong())
    }

    fun shouldReconnect(consecutiveVerificationFailures: Int, config: ReconnectConfig = ReconnectConfig()): Boolean =
        consecutiveVerificationFailures >= config.verificationFailureThreshold
}
