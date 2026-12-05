package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol

/** Explicit deterministic endpoint scoring. The weights are intentionally
 * readable: connect-level reliability dominates all positive preferences,
 * while latency and route preference only break otherwise reasonable ties. */
object EndpointSelectionPolicy {
    data class Config(
        val windowSize: Int = 10,
        val maxCandidates: Int = 3,
        val severeConnectFailureRate: Double = 0.30,
        val hardDownConnectFailureRate: Double = 0.50,
        val minimumAttemptsForRate: Int = 4,
        val manualPreferenceBonus: Int = 80,
        val currentStickinessBonus: Int = 18,
        val hysteresisMargin: Int = 24,
    )

    data class Assessment(
        val connectAttempts: Int,
        val connectFailureRate: Double,
        val recentAttempts: Int,
        val recentFailureRate: Double,
        val hardDown: Boolean,
        val degraded: Boolean,
    )

    data class ScoredEndpoint(
        val endpoint: Endpoint,
        val score: Int,
        val assessment: Assessment,
        val reasons: List<String>,
    )

    fun assess(record: EndpointHealthRecord?, config: Config = Config()): Assessment {
        if (record == null) {
            return Assessment(0, 0.0, 0, 0.0, hardDown = false, degraded = false)
        }
        val (connectAttempts, connectRate) = record.connectFailureRate(config.windowSize)
        val (recentAttempts, recentRate) = record.recentFailureRate(config.windowSize)
        val rateApplies = connectAttempts >= config.minimumAttemptsForRate
        return Assessment(
            connectAttempts = connectAttempts,
            connectFailureRate = connectRate,
            recentAttempts = recentAttempts,
            recentFailureRate = recentRate,
            hardDown = rateApplies && connectRate >= config.hardDownConnectFailureRate,
            degraded = (rateApplies && connectRate >= config.severeConnectFailureRate) || recentRate >= 0.5,
        )
    }

    /** [tiebreakSalt] is a stable per-device random string. Endpoints scoring
     * equal are ordered by a hash of salt+id rather than alphabetically, so a
     * fleet of fresh clients spreads across same-priority relays instead of
     * all piling onto the alphabetically first one. Null keeps the legacy
     * deterministic title ordering (tests, single-endpoint deployments). The
     * salt is local-only ordering input and must never be transmitted. */
    fun rank(
        endpoints: List<Endpoint>,
        records: List<EndpointHealthRecord>,
        preferredEndpointId: String?,
        networkKey: String,
        currentEndpointId: String? = null,
        config: Config = Config(),
        tiebreakSalt: String? = null,
    ): List<ScoredEndpoint> {
        val healthById = records
            .filter { it.networkKey == networkKey }
            .associateBy { it.endpointId }
        val scored = endpoints
            .filter { it.protocol != TransportProtocol.Unsupported }
            .map { endpoint ->
                val assessment = assess(healthById[endpoint.id], config)
                val reasons = mutableListOf<String>()
                val static = staticPriority(endpoint)
                var score = static
                reasons += "static:$static"
                if (endpoint.id == preferredEndpointId) {
                    score += config.manualPreferenceBonus
                    reasons += "manual:+${config.manualPreferenceBonus}"
                }
                if (endpoint.id == currentEndpointId) {
                    score += config.currentStickinessBonus
                    reasons += "current:+${config.currentStickinessBonus}"
                }
                if (assessment.connectAttempts >= config.minimumAttemptsForRate) {
                    val connectPenalty = (assessment.connectFailureRate * 300).toInt()
                    if (connectPenalty > 0) {
                        score -= connectPenalty
                        reasons += "connect-rate:-$connectPenalty"
                    }
                } else if (assessment.connectAttempts > 0) {
                    val observed = healthById[endpoint.id]
                        ?.connectAttempts(config.windowSize)
                        ?.count { !it.success && it.failureClass?.isConnectLevel() == true }
                        ?: 0
                    val penalty = observed * 14
                    if (penalty > 0) {
                        score -= penalty
                        reasons += "connect-observed:-$penalty"
                    }
                }
                val verificationPenalty = (assessment.recentFailureRate * 55).toInt()
                if (assessment.recentAttempts > 0 && verificationPenalty > 0) {
                    score -= verificationPenalty
                    reasons += "verification:-$verificationPenalty"
                }
                healthById[endpoint.id]?.lastLatencyMs?.let { latency ->
                    val latencyBonus = when {
                        latency < 150 -> 8
                        latency < 350 -> 4
                        latency > 1200 -> -8
                        else -> 0
                    }
                    if (latencyBonus != 0) {
                        score += latencyBonus
                        reasons += "latency:${if (latencyBonus > 0) "+" else ""}$latencyBonus"
                    }
                }
                ScoredEndpoint(endpoint, score, assessment, reasons)
            }
            .sortedWith(
                compareByDescending<ScoredEndpoint> { it.score }
                    .thenBy { tiebreakKey(it.endpoint.id, tiebreakSalt) }
                    .thenBy { it.endpoint.title },
            )
            .toMutableList()
        applyHysteresis(scored, currentEndpointId, preferredEndpointId, config)
        return scored.take(config.maxCandidates)
    }

    /** Reconnect hysteresis: the current endpoint keeps its place unless the
     * challenger is clearly better, the current endpoint is hard-down or the
     * leader is the explicit user preference. This prevents noisy networks
     * from flapping between nearly equal routes without overriding selection. */
    private fun applyHysteresis(
        scored: MutableList<ScoredEndpoint>,
        currentEndpointId: String?,
        preferredEndpointId: String?,
        config: Config,
    ) {
        if (currentEndpointId == null || scored.size < 2) return
        val currentIndex = scored.indexOfFirst { it.endpoint.id == currentEndpointId }
        if (currentIndex < 0 || currentIndex == 0) return
        val current = scored[currentIndex]
        val leader = scored.first()
        if (leader.endpoint.id == preferredEndpointId) return
        if (current.assessment.hardDown) return
        if (leader.score - current.score < config.hysteresisMargin) {
            scored.removeAt(currentIndex)
            scored.add(0, current)
        }
    }

    private fun tiebreakKey(endpointId: String, salt: String?): Long {
        if (salt == null) return 0L
        var hash = -3750763034362895579L
        for (byte in (salt + "\u001f" + endpointId).encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xff)
            hash *= 1099511628211L
        }
        return hash
    }

    private fun staticPriority(endpoint: Endpoint): Int = when (endpoint.routeClass) {
        EndpointRouteClass.MskRelay -> 100
        EndpointRouteClass.Direct -> 90
        EndpointRouteClass.XhttpFallback -> 72
        EndpointRouteClass.Unknown -> when (endpoint.protocol) {
            TransportProtocol.VlessXhttp -> 72
            TransportProtocol.VlessReality, TransportProtocol.VlessTls -> if (isMskLike(endpoint)) 100 else 90
            else -> 50
        }
    }

    private fun isMskLike(endpoint: Endpoint): Boolean {
        val title = endpoint.title.lowercase()
        return "moscow" in title || "msk" in title || "ru-exit" in title
    }
}
