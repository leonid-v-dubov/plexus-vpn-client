package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointHealth
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.EndpointSelectionIds
import ing.plexus.vpn.core.domain.TransportProtocol

/** Same-exit transport failover rules. The exit is deliberately derived from
 * the server-facing location title, not from transport or entry-host mechanics:
 * a reserve transport may replace the way traffic reaches an exit, never the
 * exit itself. Unknown custom subscriptions simply fail closed into exact-title
 * groups instead of silently changing egress geography. */
object TransportFailoverPolicy {
    /** Persisted user selection sentinel for the automatic EU row. The id is
     *  local-only and intentionally cannot collide with server route ids. */
    const val AutomaticFastestEuEndpointId = EndpointSelectionIds.AutomaticFastestEu

    data class Plan(
        val endpoints: List<Endpoint>,
        val preferredEndpointId: String?,
        val primaryEndpoints: List<Endpoint>,
        val reserveEndpoints: List<Endpoint>,
        val exitKey: String?,
    )

    fun isReserveTransport(endpoint: Endpoint): Boolean =
        endpoint.protocol == TransportProtocol.AmneziaWg ||
            endpoint.routeClass == EndpointRouteClass.XhttpFallback ||
            (
                endpoint.protocol == TransportProtocol.VlessXhttp &&
                    !endpoint.security.equals("reality", ignoreCase = true)
                )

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
        // Anchor on the active endpoint's exit key rather than on the plan's
        // preferred/current lookup: a reserve transport is failover machinery
        // and need not itself be present in the endpoint list.
        return endpoints.filter { isPrimaryTransport(it) && sameExit(it, activeEndpoint) }
    }

    /** Transitional inventory heuristic for the automatic EU selection. The
     * subscription does not yet publish exit geography, and the current
     * non-Russian inventory is European; once explicit exit-country metadata
     * exists this heuristic must be replaced rather than broadened. */
    fun isRussianExitTitle(title: String): Boolean {
        val normalized = title.lowercase()
        return "moscow" in normalized || "russia" in normalized ||
            "moskau" in normalized || "russland" in normalized ||
            "москва" in normalized || "россия" in normalized
    }

    /** Prior cost of the invisible second leg for a relay lane that has never
     *  been connected: entry RTT measures only client→relay, while the
     *  relay→exit leg is server-side geography the probe cannot see. 45ms is
     *  the typical Moscow→EU leg of the fleet; erring high is deliberate —
     *  overestimating a cold relay merely preserves the direct preference the
     *  fleet already had, while underestimating would flip users onto paths
     *  that have never proven themselves. Once a lane has been connected its
     *  journal end-to-end evidence replaces this prior entirely. */
    const val RelayColdStartPenaltyMs = 45

    /** Default switching margin for the automatic row: the incumbent exit
     *  keeps the selection unless a challenger beats it by more than this.
     *  Metrics are windowed minimums, so they rarely flap — but without a
     *  margin a couple of milliseconds of noise would send successive
     *  connect-time resolutions to different exits. */
    const val FastestHysteresisMarginMs = 15

    /** Resolves the automatic EU row to the fastest honestly-measured
     * non-Russian logical exit. The row metric is the best latency estimate
     * across the exit's variant family, where each lane contributes by what
     * its measurement can honestly say: a direct entry terminates on the exit
     * itself, so its handshake RTT is end-to-end propagation — but only while
     * the health journal does not consider the lane down, because a DPI-killed
     * lane still completes TCP handshakes with excellent RTT (the kill lands
     * after the handshake) and would otherwise win every comparison while
     * being useless. A relay lane's handshake RTT covers only the visible
     * first leg, so it counts at the journal's windowed end-to-end evidence
     * once the lane has carried a tunnel, or at entry RTT plus
     * [RelayColdStartPenaltyMs] before that. Rows whose family offers no
     * honest evidence at all stay out of the comparison rather than winning
     * it by absence. */
    fun fastestEuropeanExit(
        endpoints: List<Endpoint>,
        activeEndpointId: String?,
        latencyByEndpointId: Map<String, Int>,
        endToEndLatencyByEndpointId: Map<String, Int> = emptyMap(),
        hysteresisMarginMs: Int = FastestHysteresisMarginMs,
    ): Endpoint? {
        val europeanRows = visibleEndpoints(endpoints, activeEndpointId)
            .filter { it.protocol != TransportProtocol.Unsupported }
            .filterNot { isRussianExitTitle(it.title) }
        if (europeanRows.isEmpty()) return null
        // Entry latency says nothing about reachability: a DPI-killed exit
        // still completes TCP handshakes with excellent RTT (the kill lands
        // after the handshake), so the raw ping winner can be a chronically
        // failing server. An exit steps aside only when the health journal
        // considers EVERY one of its transport variants down — a dead direct
        // entry must not exile an exit whose relay variant still connects.
        // Unless all European exits are down, where a sick exit still beats
        // no exit at all.
        val europeanEndpoints = endpoints
            .filter { it.protocol != TransportProtocol.Unsupported }
            .filterNot { isRussianExitTitle(it.title) }
        val fullyDownExitKeys = europeanEndpoints
            .groupBy(::exitKey)
            .filterValues { variants -> variants.isNotEmpty() && variants.all { it.health == EndpointHealth.Down } }
            .keys
        // Symmetric server-side evidence: an exit whose every primary variant
        // carries the damped lane-down verdict is degraded as a whole and
        // steps aside for any exit with a healthy measured path — the per-variant
        // filtering inside metricFor alone would still let its latency compete
        // numerically and a degraded exit could beat a healthy one.
        val fullyLaneDownExitKeys = europeanEndpoints
            .groupBy(::exitKey)
            .filterValues { variants ->
                val primaries = variants.filter { isPrimaryTransport(it) }
                primaries.isNotEmpty() && primaries.all { it.laneDown }
            }
            .keys
        // Degradation tiers stay ordered in the fallback: a lane-down exit is
        // damped degradation evidence and still beats a locally dead one, so
        // when every exit is lane-down the comparison restores them — but
        // never the locally down ones, which only return when literally every
        // exit is down.
        val liveRows = europeanRows.filterNot { exitKey(it) in fullyDownExitKeys }
        val rows = liveRows
            .filterNot { exitKey(it) in fullyLaneDownExitKeys }
            .ifEmpty { liveRows }
            .ifEmpty { europeanRows }

        fun metricFor(row: Endpoint): Int? {
            val variants = europeanEndpoints
                .filter { exitKey(it) == exitKey(row) }
                .filter { isPrimaryTransport(it) }
                .filter { it.health != EndpointHealth.Down }
            // Within a surviving exit the lane-down variants still step aside
            // for their healthier siblings — a partially degraded exit is
            // represented by the lane a connect would actually prefer.
            val laneHealthy = variants.filterNot { it.laneDown }
            val candidates = (laneHealthy.ifEmpty { variants })
                .mapNotNull { variant ->
                    when (variant.routeClass) {
                        EndpointRouteClass.MskRelay -> {
                            val endToEnd = endToEndLatencyByEndpointId[variant.id]
                            val entry = latencyByEndpointId[variant.id] ?: variant.latencyMs
                            val laneLeg = variant.laneLatencyMs
                            when {
                                endToEnd != null -> endToEnd
                                entry != null && laneLeg != null ->
                                    // server path-quality probe of the lane
                                    // (full HTTPS round trip, not a network
                                    // RTT) plus the local entry handshake:
                                    // a monotone ordering estimate for a lane
                                    // that never carried a tunnel yet — locally
                                    // measured end-to-end tunnel evidence above
                                    // always outranks it when it exists
                                    entry + laneLeg
                                entry != null -> entry + RelayColdStartPenaltyMs
                                else -> null
                            }
                        }
                        else -> latencyByEndpointId[variant.id] ?: variant.latencyMs
                    }
                }
            return candidates.minOrNull()
        }

        val best = rows
            .mapNotNull { row -> metricFor(row)?.let { row to it } }
            .minByOrNull { (_, metric) -> metric }
            ?: return rows.first()
        // Hysteresis against the incumbent exit: noise must not move the user
        // between exits across successive connect-time resolutions. The
        // incumbent compares by the same honest family metric, so a genuinely
        // faster challenger still wins once it clears the margin.
        val activeKey = activeEndpointId
            ?.let { id -> endpoints.firstOrNull { it.id == id } }
            ?.let(::exitKey)
        if (activeKey != null) {
            val incumbent = rows.firstOrNull { exitKey(it) == activeKey }
            val incumbentMetric = incumbent?.let(::metricFor)
            if (incumbent != null && incumbentMetric != null &&
                exitKey(best.first) != activeKey &&
                incumbentMetric <= best.second + hysteresisMarginMs
            ) {
                return incumbent
            }
        }
        return best.first
    }

    /** Whether an endpoint id belongs to a synthetic vkturn fallback
     * candidate. The ui needs this to surface the censorship-fallback notice:
     * vkturn endpoints never appear in the subscription document, so a plain
     * id lookup against the stored snapshot misses them. */
    fun isVkturnCandidateId(endpointId: String?): Boolean =
        endpointId != null && (endpointId.endsWith(":vkturn") || endpointId.contains(":vkturn@"))

    /** The carrier suffix of a synthetic vkturn candidate id, or null when the
     * id carries none. `<exit>:vkturn@directudp` rides the direct datagram
     * path, `<exit>:vkturn@turn` the relayed one; a bare `<exit>:vkturn` id
     * from older snapshots implies the relayed carrier. */
    fun vkturnCarrierSuffix(endpointId: String?): String? =
        endpointId?.substringAfter(":vkturn@", "")?.ifBlank { null }

    /** Synthetic vkturn fallback candidates: one per carrier per distinct
     * exit in the candidate list, sharing that exit's title so [sameExit] keeps
     * them inside the same-exit failover universe. The `<exit>:vkturn@<carrier>`
     * id is stable across refreshes so health and throughput evidence accumulate
     * per carrier on one identity. These endpoints carry no server material —
     * the vkturn connect path pulls its parameters from the encrypted
     * device-peer store at attempt time. */
    fun vkturnCandidates(endpoints: List<Endpoint>): List<Endpoint> =
        endpoints
            .filter { it.protocol != TransportProtocol.Unsupported }
            .distinctBy(::exitKey)
            .flatMap { exitRepresentative ->
                // The direct path sorts first inside the exit's vkturn class:
                // it is the cheaper connect (no harvest, no relay, lower
                // latency) and fails fast where filtered, letting scoped
                // health evidence demote it without costing the relayed path.
                listOf("directudp", "turn").map { carrier ->
                    Endpoint(
                        id = exitKey(exitRepresentative) + ":vkturn@" + carrier,
                        title = exitRepresentative.title,
                        protocol = TransportProtocol.AmneziaWg,
                    )
                }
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
