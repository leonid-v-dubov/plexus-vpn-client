package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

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
    val selectionTiebreakSalt: String? = null,
    val pinnedEndpointId: String? = null,
    val maxTotalAttempts: Int = DefaultMaxTotalAttempts,
    val maxAttemptsPerEndpoint: Int = DefaultMaxAttemptsPerEndpoint,
    val preflightTimeoutMs: Long = 2_000,
    val tunnelStartTimeoutMs: Long = 7_000,
    val verificationTimeoutMs: Long = 9_000,
) {
    companion object {
        const val DefaultMaxTotalAttempts = 6
        const val DefaultMaxAttemptsPerEndpoint = 2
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
            config = selectionConfig,
            tiebreakSalt = plan.selectionTiebreakSalt,
            nowEpochSeconds = health.currentEpochSeconds(),
        ).map { it.endpoint }
        val candidates = if (plan.pinnedEndpointId == null) {
            ranked
        } else {
            val pinned = ranked.firstOrNull { it.id == plan.pinnedEndpointId }
                ?: plan.endpoints.firstOrNull { it.id == plan.pinnedEndpointId }
            if (pinned == null) ranked else listOf(pinned) + ranked.filter { it.id != plan.pinnedEndpointId }
        }
        if (candidates.isEmpty()) return ConnectRunResult.NoEndpoints
        emit(ConnectProgress.CandidatesOrdered(candidates))
        val queue = candidates.toMutableList()

        var attempts = 0
        var lastFailureClass = ConnectFailureClass.Unknown
        var lastFailureEndpoint: Endpoint? = null
        var backoffIndex = 0
        val attemptedEndpointIds = mutableSetOf<String>()

        var candidateIndex = 0
        candidateLoop@ while (candidateIndex < queue.size) {
            val endpoint = queue[candidateIndex]
            attemptedEndpointIds += endpoint.id
            var endpointAttempt = 0
            val endpointAttemptLimit = if (endpoint.id == plan.pinnedEndpointId) 1 else plan.maxAttemptsPerEndpoint
            while (endpointAttempt < endpointAttemptLimit && attempts < plan.maxTotalAttempts) {
                endpointAttempt++
                attempts++
                emit(
                    ConnectProgress.AttemptStarted(
                        endpoint = endpoint,
                        attemptNumber = attempts,
                        maxAttempts = plan.maxTotalAttempts,
                        retryOfEndpoint = endpointAttempt > 1,
                    ),
                )
                val outcome = runAttempt(endpoint, plan, operations)
                if (outcome.failureClass == null) {
                    emit(ConnectProgress.AttemptSucceeded(endpoint, outcome.latencyMs))
                    return ConnectRunResult.Success(endpoint, outcome.latencyMs, attempts)
                }
                val failure = outcome.failureClass
                lastFailureClass = failure
                lastFailureEndpoint = endpoint
                health.recordConnectFailure(endpoint.id, plan.networkKey, failure)
                val canRetryEndpoint = failure.isRetryableConnectLevel() &&
                    endpointAttempt < endpointAttemptLimit &&
                    attempts < plan.maxTotalAttempts
                if (!canRetryEndpoint && failure in DECOY_RETRY_FAILURES) {
                    alternateDecoy(endpoint, plan.endpoints, attemptedEndpointIds, queue, candidateIndex)?.let { sibling ->
                        queue.add(candidateIndex + 1, sibling)
                    }
                }
                val nextEndpoint = when {
                    canRetryEndpoint -> endpoint
                    candidateIndex + 1 < queue.size -> queue[candidateIndex + 1]
                    else -> null
                }
                emit(ConnectProgress.AttemptFailed(endpoint, failure, nextEndpoint))
                if (canRetryEndpoint) {
                    backoffIndex++
                    val delayMs = backoffPolicy.delayMs(backoffIndex)
                    emit(ConnectProgress.Backoff(delayMs, endpoint))
                    if (delayMs > 0) delay(delayMs)
                    continue
                }
                break
            }
            if (candidateIndex + 1 < queue.size && attempts < plan.maxTotalAttempts) {
                backoffIndex++
                val delayMs = backoffPolicy.delayMs(backoffIndex)
                emit(ConnectProgress.Backoff(delayMs, queue[candidateIndex + 1]))
                if (delayMs > 0) delay(delayMs)
            }
            if (attempts >= plan.maxTotalAttempts) break@candidateLoop
            candidateIndex++
        }
        return ConnectRunResult.Failure(lastFailureClass, lastFailureEndpoint, attempts)
    }

    private companion object {
        /** Failures where the TCP path clearly came up but the tunnel did not —
         * exactly the signature of a burned decoy rather than a dead host. A
         * connect-level failure instead means the host:port itself is unreachable,
         * and the sibling decoy on the same address would waste seconds. */
        val DECOY_RETRY_FAILURES = setOf(
            ConnectFailureClass.TunnelVerification,
            ConnectFailureClass.TlsHandshake,
        )
    }

    /** The other REALITY decoy of the same direct path: same edge server:port,
     * different endpoint identity, never tried in this run. The selection policy
     * drops such siblings from the ranked window so they cannot starve relays;
     * this is the single controlled re-entry point for them. */
    private fun alternateDecoy(
        endpoint: Endpoint,
        allEndpoints: List<Endpoint>,
        attemptedEndpointIds: Set<String>,
        queue: List<Endpoint>,
        candidateIndex: Int,
    ): Endpoint? {
        if (endpoint.routeClass != EndpointRouteClass.Direct) return null
        return allEndpoints.firstOrNull { candidate ->
            candidate.id != endpoint.id &&
                candidate.routeClass == EndpointRouteClass.Direct &&
                candidate.server.equals(endpoint.server, ignoreCase = true) &&
                candidate.port == endpoint.port &&
                candidate.id !in attemptedEndpointIds &&
                (candidateIndex + 1 until queue.size).none { queue[it].id == candidate.id }
        }
    }

    private data class AttemptOutcome(
        val failureClass: ConnectFailureClass?,
        val latencyMs: Long? = null,
    )

    private suspend fun runAttempt(
        endpoint: Endpoint,
        plan: ConnectPlan,
        operations: TunnelOperations,
    ): AttemptOutcome {
        try {
            val preflight = operations.preflightConnect(endpoint, plan.preflightTimeoutMs)
            if (!preflight.success) {
                operations.teardownTunnel()
                return AttemptOutcome(preflight.failureClass ?: ConnectFailureClass.ConnectTimeout)
            }
            val started = operations.startTunnel(endpoint, plan.tunnelStartTimeoutMs)
            if (!started.success) {
                operations.teardownTunnel()
                return AttemptOutcome(started.failureClass ?: ConnectFailureClass.EngineCrash)
            }
            val verified = operations.verifyTunnel(endpoint, plan.verificationTimeoutMs)
            if (!verified.success) {
                operations.teardownTunnel()
                return AttemptOutcome(verified.failureClass ?: ConnectFailureClass.TunnelVerification)
            }
            health.recordConnectSuccess(endpoint.id, plan.networkKey, verified.latencyMs)
            return AttemptOutcome(null, verified.latencyMs)
        } catch (cancelled: CancellationException) {
            operations.teardownTunnel()
            throw cancelled
        } catch (_: Throwable) {
            operations.teardownTunnel()
            return AttemptOutcome(ConnectFailureClass.Unknown)
        }
    }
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
