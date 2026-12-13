package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol

/** Decides when a refreshed subscription justifies a soft relay rebalance.
 * The refresh itself is not a connectivity failure: clients already sitting on
 * a healthy backup must not all flap back at once. Only three server-visible
 * topology signals qualify — the current relay is below the best published
 * priority, inventory gained a physical relay, or a previously demoted relay
 * regained priority — and even then only the installations whose rendezvous
 * assignment now points at another physical relay reconnect. The delay is a
 * deterministic per-installation jitter so the fleet drains gradually instead
 * of reconnecting in one synchronized wave. */
object RelayRebalancePolicy {
    const val MinDelayMs: Long = 60_000L
    const val MaxDelayMs: Long = 300_000L

    enum class Reason {
        CurrentRelayDemoted,
        RelayInventoryExpanded,
        RelayPriorityRestored,
    }

    data class Decision(
        val reason: Reason,
        val targetEndpointId: String,
        val delayMs: Long,
    )

    fun evaluate(
        beforeEndpoints: List<Endpoint>,
        afterEndpoints: List<Endpoint>,
        currentEndpointId: String?,
        networkKey: String,
        tiebreakSalt: String?,
    ): Decision? {
        if (currentEndpointId == null || tiebreakSalt == null) return null
        val current = afterEndpoints.firstOrNull { it.id == currentEndpointId } ?: return null
        if (current.routeClass != EndpointRouteClass.MskRelay) return null
        val afterRelays = relays(afterEndpoints)
        if (afterRelays.map(::relayGroupKey).distinct().size < 2) return null

        val beforeGroups = relays(beforeEndpoints).map(::relayGroupKey).toSet()
        val afterGroups = afterRelays.map(::relayGroupKey).toSet()
        val expandedGroups = afterGroups - beforeGroups
        val beforeBestPriority = bestPriorityByGroup(relays(beforeEndpoints))
        val afterBestPriority = bestPriorityByGroup(afterRelays)
        val inventoryExpanded = expandedGroups.isNotEmpty()
        val priorityRestored = afterGroups.any { group ->
            val before = beforeBestPriority[group]
            val after = afterBestPriority[group]
            before != null && after != null && after > before
        }
        if (!inventoryExpanded && !priorityRestored) {
            // A pure demotion is still evaluated below through the relative
            // priority comparison; without any priority delta or inventory
            // expansion there is no server-side reason to spend a reconnect.
            if ((afterBestPriority[relayGroupKey(current)] ?: 0) >= afterBestPriority.values.max()) {
                return null
            }
        }

        val target = EndpointSelectionPolicy.rank(
            endpoints = afterEndpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = networkKey,
            currentEndpointId = null,
            tiebreakSalt = tiebreakSalt,
        ).firstOrNull { it.endpoint.routeClass == EndpointRouteClass.MskRelay }?.endpoint ?: return null
        val currentGroup = relayGroupKey(current)
        val targetGroup = relayGroupKey(target)
        if (targetGroup == currentGroup) return null

        val currentPriority = afterBestPriority[currentGroup] ?: 0
        val targetPriority = afterBestPriority[targetGroup] ?: 0
        val targetPriorityBefore = beforeBestPriority[targetGroup]
        val reason = when {
            targetPriority > currentPriority -> Reason.CurrentRelayDemoted
            targetGroup in expandedGroups -> Reason.RelayInventoryExpanded
            targetPriorityBefore != null && targetPriority > targetPriorityBefore -> Reason.RelayPriorityRestored
            else -> return null
        }
        return Decision(
            reason = reason,
            targetEndpointId = target.id,
            delayMs = jitterMs(tiebreakSalt, reason.name + ":" + targetGroup),
        )
    }

    private fun relays(endpoints: List<Endpoint>): List<Endpoint> = endpoints.filter {
        it.routeClass == EndpointRouteClass.MskRelay && it.protocol != TransportProtocol.Unsupported
    }

    private fun relayGroupKey(endpoint: Endpoint): String =
        endpoint.server.lowercase() + ":" + endpoint.port

    private fun bestPriorityByGroup(relays: List<Endpoint>): Map<String, Int> = relays
        .groupBy(::relayGroupKey)
        .mapValues { (_, endpoints) -> endpoints.maxOf { it.routePriority ?: 0 } }

    private fun jitterMs(salt: String, key: String): Long {
        val span = MaxDelayMs - MinDelayMs + 1L
        var hash = -3750763034362895579L
        for (byte in (salt + "\u001f" + key).encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xff)
            hash *= 1099511628211L
        }
        val slot = ((hash % span) + span) % span
        return MinDelayMs + slot
    }
}
