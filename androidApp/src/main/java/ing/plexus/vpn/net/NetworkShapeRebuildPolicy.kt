package ing.plexus.vpn.net

/** Stateful hysteresis for address-family rebuilds. The raw network-shape
 * comparison is intentionally instantaneous, but acting on it instantly turns
 * a seconds-long wifi revalidation flap into a full tunnel reselection. This
 * policy requires the same mismatch direction to survive several live
 * re-samples before a rebuild is allowed. The directions are asymmetric:
 * an interface that over-advertises IPv6 can blackhole dual-stack traffic and
 * is repaired quickly, while a conservatively IPv4-only interface on a
 * v6-capable network is benign and never rebuilds: Android answers its IPv6
 * lookups with `unreachable default` in the VPN table, so applications fall
 * back to IPv4 instantly and the next natural reconnect mirrors the regained
 * capability. The missing direction is still classified and tracked so the
 * caller can log the transition, it just never escalates. */
class NetworkShapeRebuildPolicy(
    private val overadvertisedPersistMs: Long = DefaultOveradvertisedPersistMs,
    private val postRebuildHolddownMs: Long = DefaultPostRebuildHolddownMs,
    private val minimumEvaluations: Int = DefaultMinimumEvaluations,
) {
    enum class MismatchKind {
        /** Live interface advertises ::/0 while the selected physical network
         * lost global IPv6. This is the dangerous direction because v6-capable
         * applications may prefer a route the protected sockets cannot use. */
        OveradvertisedIpv6,

        /** Live interface is IPv4-only while the selected physical network has
         * global IPv6. Benign: the VPN table's `unreachable default` fails
         * IPv6 instantly, so this is reported for observability but never
         * escalates to a rebuild. */
        MissingIpv6,
    }

    data class Decision(
        val rebuildRequired: Boolean,
        val mismatchKind: MismatchKind?,
        val evidenceUsable: Boolean,
        val pendingSinceMs: Long?,
        val evaluations: Int,
        val holddownRemainingMs: Long,
    )

    var pendingMismatchKind: MismatchKind? = null
        private set
    private var pendingSinceMs = 0L
    private var pendingEvaluations = 0

    fun evaluate(
        interfaceIpv6Enabled: Boolean,
        candidates: List<UnderlyingNetworkSelection.Candidate>,
        nowMs: Long,
        lastRebuildAtMs: Long,
    ): Decision {
        val evidenceUsable = UnderlyingNetworkSelection.defaultNetwork(candidates)?.validated == true
        val mismatchKind = if (evidenceUsable) mismatchKind(interfaceIpv6Enabled, candidates) else null
        if (!evidenceUsable) {
            return Decision(
                rebuildRequired = false,
                mismatchKind = null,
                evidenceUsable = false,
                pendingSinceMs = pendingSinceMs.takeIf { pendingMismatchKind != null },
                evaluations = pendingEvaluations,
                holddownRemainingMs = 0L,
            )
        }
        if (mismatchKind == null) {
            reset()
            return Decision(
                rebuildRequired = false,
                mismatchKind = null,
                evidenceUsable = true,
                pendingSinceMs = null,
                evaluations = 0,
                holddownRemainingMs = 0L,
            )
        }
        if (pendingMismatchKind != mismatchKind) {
            pendingMismatchKind = mismatchKind
            pendingSinceMs = nowMs
            pendingEvaluations = 1
        } else {
            pendingEvaluations += 1
        }
        val persisted = when (mismatchKind) {
            MismatchKind.MissingIpv6 -> false
            MismatchKind.OveradvertisedIpv6 -> pendingEvaluations >= minimumEvaluations &&
                nowMs - pendingSinceMs >= overadvertisedPersistMs
        }
        val holddownRemainingMs = if (lastRebuildAtMs >= 0L) {
            (postRebuildHolddownMs - (nowMs - lastRebuildAtMs)).coerceAtLeast(0L)
        } else {
            0L
        }
        return Decision(
            rebuildRequired = persisted && holddownRemainingMs == 0L,
            mismatchKind = mismatchKind,
            evidenceUsable = true,
            pendingSinceMs = pendingSinceMs,
            evaluations = pendingEvaluations,
            holddownRemainingMs = holddownRemainingMs,
        )
    }

    fun reset() {
        pendingMismatchKind = null
        pendingSinceMs = 0L
        pendingEvaluations = 0
    }

    private fun mismatchKind(
        interfaceIpv6Enabled: Boolean,
        candidates: List<UnderlyingNetworkSelection.Candidate>,
    ): MismatchKind? {
        val protectedNetwork = UnderlyingNetworkSelection.defaultNetwork(candidates)
        if (protectedNetwork?.validated != true) return null
        return when {
            interfaceIpv6Enabled && !protectedNetwork.hasGlobalIpv6 -> MismatchKind.OveradvertisedIpv6
            !interfaceIpv6Enabled && protectedNetwork.hasGlobalIpv6 -> MismatchKind.MissingIpv6
            else -> null
        }
    }

    companion object {
        const val DefaultOveradvertisedPersistMs = 10_000L
        const val DefaultPostRebuildHolddownMs = 30_000L
        const val DefaultMinimumEvaluations = 3
    }
}
