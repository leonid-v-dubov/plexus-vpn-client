package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass

/** Stage-1 cost posture. ConnectivityFirst is the shipped behavior and must
 * remain byte-for-byte unchanged; ForeignTrafficSaving is dormant scaffolding
 * for the foreign-traffic metering response and is never user-visible yet. */
enum class TrafficCostProfile {
    ConnectivityFirst,
    ForeignTrafficSaving,
}

enum class TrafficCostWarning {
    /** Saving mode wanted a domestic relay entry, but the usable inventory or
     * health evidence left only foreign-visible entries. A stage-2 UI can
     * surface this state; stage 1 only carries it in the pure policy result. */
    OnlyForeignEntriesHealthy,
}

/** Pure routing-cost classification helpers. These helpers deliberately use
 * explicit route metadata first and the legacy relay-class meaning second;
 * they do not grow endpoint-name heuristics. */
object TrafficCostPolicy {
    /** A strong static preference inside saving mode. Connect-level evidence
     * still dominates it through the ordinary score stages, so this never
     * sacrifices connectivity for cost savings. */
    const val RuEntryRelayBonus = 40
    const val SelfstealDecoyBonus = 12
    const val VkDecoyBonus = 6

    data class CandidateUniverse(
        val endpoints: List<Endpoint>,
        val warning: TrafficCostWarning? = null,
    )

    /** In saving mode foreign-visible direct entries and the Cloudflare reserve
     * are filtered while a healthy-enough RU-entry relay exists. Relay entries
     * remain fail-open when they have no evidence; degraded relays still count
     * as usable because cost mode must not collapse connectivity merely due to
     * a quality warning. If no such relay exists, the original universe is
     * retained. The dormant warning is emitted only when at least one
     * foreign-visible entry is itself usable — the state means what it says,
     * rather than merely reporting that no domestic relay is configured. */
    fun candidateUniverse(
        endpoints: List<Endpoint>,
        costProfile: TrafficCostProfile,
        entryUsable: (Endpoint) -> Boolean,
    ): CandidateUniverse {
        if (costProfile == TrafficCostProfile.ConnectivityFirst) {
            return CandidateUniverse(endpoints)
        }
        val relays = endpoints.filter { it.routeClass == EndpointRouteClass.MskRelay }
        val hasUsableRuRelay = relays.any { isRuEntryRelay(it) && entryUsable(it) }
        return if (hasUsableRuRelay) {
            CandidateUniverse(relays)
        } else {
            val usableForeignVisibleEntry = endpoints.any { !isRuEntryRelay(it) && entryUsable(it) }
            CandidateUniverse(
                endpoints = endpoints,
                warning = if (usableForeignVisibleEntry) TrafficCostWarning.OnlyForeignEntriesHealthy else null,
            )
        }
    }

    /** Relay entries without explicit geography are legacy Moscow relays: the
     * route class itself predates multi-country relay metadata. Explicit
     * non-Russian markers must not be reinterpreted as domestic. */
    fun isRuEntryRelay(endpoint: Endpoint): Boolean =
        endpoint.routeClass == EndpointRouteClass.MskRelay &&
            (endpoint.entryCountry == null || endpoint.entryCountry == "ru")

    /** Static decoy preference for saving mode. Selfsteal is recognized only
     * through explicit route metadata because its domain is deployment-specific;
     * the vk family additionally has the stable `vk.ru` camouflage signal. */
    fun domesticDecoyBonus(endpoint: Endpoint): Int {
        val routeId = endpoint.routeId.orEmpty().lowercase()
        return when {
            "selfsteal" in routeId -> SelfstealDecoyBonus
            routeId == "reality-vk" || routeId.endsWith("-vk") || endpoint.sni == "vk.ru" -> VkDecoyBonus
            else -> 0
        }
    }
}
