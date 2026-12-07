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

    /** Reserve rows are implementation detail while any primary of their exit
     *  is viable. They become visible when the reserve itself is active, when
     *  there is no primary at all, or when every same-exit primary has enough
     *  connect-level evidence to be considered hard-down on this network. */
    fun visibleEndpoints(
        endpoints: List<Endpoint>,
        records: List<EndpointHealthRecord>,
        networkKey: String,
        activeEndpointId: String?,
    ): List<Endpoint> {
        val healthById = records
            .filter { it.networkKey == networkKey }
            .associateBy { it.endpointId }
        return endpoints.filter { endpoint ->
            if (!isReserveTransport(endpoint)) return@filter true
            val primaries = endpoints.filter { isPrimaryTransport(it) && sameExit(it, endpoint) }
            when {
                primaries.isEmpty() -> true
                endpoint.id == activeEndpointId -> true
                else -> primaries.all { primary ->
                    primaryUnavailable(healthById[primary.id])
                }
            }
        }
    }

    /** Visibility follows user-facing service health, not only the stricter
     * hard-down connect-rate classifier. Two consecutive failures are the same
     * evidence threshold the service monitor uses before reconnecting, and they
     * cover TLS-shaped blocking that never reaches the TCP connect stage. */
    private fun primaryUnavailable(record: EndpointHealthRecord?): Boolean {
        if (record == null) return false
        if (EndpointSelectionPolicy.assess(record).hardDown) return true
        val recent = record.events.takeLast(2)
        return recent.size == 2 && recent.all { !it.success }
    }
}
