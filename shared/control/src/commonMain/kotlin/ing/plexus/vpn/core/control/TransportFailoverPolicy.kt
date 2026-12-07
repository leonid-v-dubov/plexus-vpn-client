package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol

/** Same-exit transport failover rules. The exit is deliberately derived from
 * the server-facing location title, not from transport or entry-host mechanics:
 * a reserve transport may replace the way traffic reaches an exit, never the
 * exit itself. Unknown custom subscriptions simply fail closed into exact-title
 * groups instead of silently changing egress geography. */
object TransportFailoverPolicy {
    data class Plan(
        val endpoints: List<Endpoint>,
        val preferredEndpointId: String?,
        val primaryEndpoints: List<Endpoint>,
        val reserveEndpoints: List<Endpoint>,
        val exitKey: String?,
    )

    fun isReserveTransport(endpoint: Endpoint): Boolean =
        endpoint.protocol == TransportProtocol.VlessXhttp || endpoint.routeClass == EndpointRouteClass.XhttpFallback

    fun isPrimaryTransport(endpoint: Endpoint): Boolean =
        endpoint.protocol != TransportProtocol.Unsupported && !isReserveTransport(endpoint)

    fun exitKey(endpoint: Endpoint): String = endpoint.title
        .trim()
        .lowercase()
        .replace(Regex("\\s+"), " ")
        .ifBlank { "unknown" }

    fun sameExit(first: Endpoint, second: Endpoint): Boolean = exitKey(first) == exitKey(second)

    /** Builds the candidate universe for one connect attempt. A manually or
     * automatically selected endpoint pins the exit; only transports inside
     * that same exit may participate. If legacy local state points at a
     * reserve transport, the effective preference is moved back to a primary
     * transport of the same exit — reserve transports are failover machinery,
     * not user-selectable routes. */
    fun plan(
        endpoints: List<Endpoint>,
        preferredEndpointId: String?,
        currentEndpointId: String? = null,
    ): Plan {
        val supported = endpoints.filter { it.protocol != TransportProtocol.Unsupported }
        if (supported.isEmpty()) {
            return Plan(emptyList(), preferredEndpointId, emptyList(), emptyList(), null)
        }
        val explicit = supported.firstOrNull { it.id == preferredEndpointId }
        val current = supported.firstOrNull { it.id == currentEndpointId }
        val anchor = explicit ?: current ?: supported.first()
        val key = exitKey(anchor)
        val sameExit = supported.filter { exitKey(it) == key }
        val primaries = sameExit.filter(::isPrimaryTransport)
        val reserves = sameExit.filter(::isReserveTransport)
        val effectivePreferred = when {
            explicit != null && isReserveTransport(explicit) && primaries.isNotEmpty() -> primaries.first().id
            else -> explicit?.id
        }
        return Plan(sameExit, effectivePreferred, primaries, reserves, key)
    }

    fun recoveryPrimaries(endpoints: List<Endpoint>, activeEndpoint: Endpoint): List<Endpoint> {
        if (!isReserveTransport(activeEndpoint)) return emptyList()
        return plan(endpoints, activeEndpoint.id, activeEndpoint.id).primaryEndpoints
    }

    /** User-visible rows are logical exits, not transport mechanics. A direct
     * path, several country relays and the xhttp reserve of the same exit collapse
     * into one row; the active technical endpoint wins while connected so health
     * and speed measurements describe the path actually carrying traffic. */
    fun visibleEndpoints(
        endpoints: List<Endpoint>,
        activeEndpointId: String?,
    ): List<Endpoint> {
        val rows = LinkedHashMap<String, Endpoint>()
        endpoints.forEach { endpoint ->
            val key = exitKey(endpoint)
            val existing = rows[key]
            rows[key] = chooseRepresentative(existing, endpoint, activeEndpointId)
        }
        return rows.values.toList()
    }

    private fun chooseRepresentative(existing: Endpoint?, candidate: Endpoint, activeEndpointId: String?): Endpoint {
        if (existing == null) return candidate
        if (candidate.id == activeEndpointId && existing.id != activeEndpointId) return candidate
        if (existing.id == activeEndpointId) return existing
        val existingPrimary = isPrimaryTransport(existing)
        val candidatePrimary = isPrimaryTransport(candidate)
        if (!existingPrimary && candidatePrimary) return candidate
        if (existingPrimary && !candidatePrimary) return existing
        return if (representativePriority(candidate) < representativePriority(existing)) candidate else existing
    }

    private fun representativePriority(endpoint: Endpoint): Int = when (endpoint.routeClass) {
        EndpointRouteClass.Direct -> 0
        EndpointRouteClass.MskRelay -> 1
        EndpointRouteClass.XhttpFallback -> 2
        EndpointRouteClass.Unknown -> if (isReserveTransport(endpoint)) 2 else 1
    }
}
