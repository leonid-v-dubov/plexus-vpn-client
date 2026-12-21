package ing.plexus.vpn.core.control

/** Connected-session route-quality evidence. Binary verification answers only
 * "does the tunnel carry bytes"; this policy is the deliberately conservative
 * layer above it. Degradation is relative to the best latency the same route
 * already demonstrated on this network, with an absolute floor so ordinary
 * slow networks do not flap. A direct physical-network reference is the veto:
 * when the underlying network is comparably slow the episode is positively
 * network-limited; when the reference cannot be measured the sample stays
 * inconclusive rather than route blame. */
object TunnelQualityPolicy {
    const val DegradedAbsoluteFloorMs = 2_500L
    const val HealthyAbsoluteCeilingMs = 1_200L
    const val DegradedBaselineMultiplier = 4L
    const val HealthyBaselineMultiplier = 2L
    const val DirectReferenceMultiplier = 2L
    const val DirectReferenceFloorMs = 1_000L
    const val RequiredDegradedEvidence = 2
    const val EvidenceWindowMs = 10L * 60L * 1000L
    const val SelectionEvidenceTtlSeconds = 6L * 60L * 60L

    enum class Verdict {
        Healthy,
        Degraded,
        NetworkLimited,
        Inconclusive,
    }

    data class EvidenceState(
        val degradedCount: Int = 0,
        val lastDegradedAtMs: Long? = null,
        val confirmationProbePending: Boolean = false,
    )

    fun degradedThresholdMs(connectBaselineLatencyMs: Long?): Long {
        val baseline = connectBaselineLatencyMs?.takeIf { it > 0L }
        val relative = baseline?.times(DegradedBaselineMultiplier) ?: 0L
        return maxOf(DegradedAbsoluteFloorMs, relative)
    }

    fun healthyThresholdMs(connectBaselineLatencyMs: Long?): Long {
        val baseline = connectBaselineLatencyMs?.takeIf { it > 0L }
        val relative = baseline?.times(HealthyBaselineMultiplier) ?: 0L
        return maxOf(HealthyAbsoluteCeilingMs, relative)
    }

    fun evaluate(
        probeLatencyMs: Long,
        connectBaselineLatencyMs: Long?,
        directReferenceLatencyMs: Long?,
    ): Verdict {
        if (probeLatencyMs <= healthyThresholdMs(connectBaselineLatencyMs)) return Verdict.Healthy
        if (probeLatencyMs < degradedThresholdMs(connectBaselineLatencyMs)) return Verdict.Inconclusive
        // A missing reference is not positive evidence about the physical
        // network: keep the episode open but do not count this sample. Only a
        // measured comparably slow reference is the active NetworkLimited veto.
        val reference = directReferenceLatencyMs?.takeIf { it > 0L } ?: return Verdict.Inconclusive
        val routeAllowance = maxOf(DirectReferenceFloorMs, reference * DirectReferenceMultiplier)
        return if (probeLatencyMs <= routeAllowance) Verdict.NetworkLimited else Verdict.Degraded
    }

    /** Degraded evidence is a sliding episode, not a lifetime counter: samples
     * separated by long inconclusive periods cannot combine into a failover. */
    fun evidenceExpired(nowMs: Long, lastDegradedAtMs: Long?): Boolean =
        lastDegradedAtMs != null && nowMs - lastDegradedAtMs > EvidenceWindowMs

    fun nextEvidence(state: EvidenceState, verdict: Verdict, nowMs: Long): EvidenceState {
        val current = if (evidenceExpired(nowMs, state.lastDegradedAtMs)) EvidenceState() else state
        return when (verdict) {
            Verdict.Healthy,
            Verdict.NetworkLimited,
            -> EvidenceState()
            Verdict.Inconclusive -> current.copy(confirmationProbePending = false)
            Verdict.Degraded -> {
                val count = current.degradedCount + 1
                EvidenceState(
                    degradedCount = count,
                    lastDegradedAtMs = nowMs,
                    confirmationProbePending = count < RequiredDegradedEvidence,
                )
            }
        }
    }
}
