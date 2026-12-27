package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol

/** Explicit deterministic endpoint scoring. The weights are intentionally
 * readable: connect-level reliability dominates route preference. A direct
 * same-exit path is preferred on a fresh network; relay and reserve paths take
 * over only after connect-level evidence says direct is unhealthy there.
 * Latency is display/probe evidence only here — transport failover must never
 * turn into latency-based exit picking. */
object EndpointSelectionPolicy {
    internal const val DIRECT_IPV6_ROUTE_ID = "reality-v6"

    data class Config(
        val windowSize: Int = 10,
        val baseCandidates: Int = 3,
        val relayGroupsBeforeReserve: Int = 2,
        val severeConnectFailureRate: Double = 0.30,
        val hardDownConnectFailureRate: Double = 0.50,
        val minimumAttemptsForRate: Int = 4,
        val manualPreferenceBonus: Int = 80,
        val currentStickinessBonus: Int = 18,
        val hysteresisMargin: Int = 24,
        val throughputDemotionPenalty: Int = 72,
        val qualityDemotionPenalty: Int = 72,
        /** Server-published lane hysteresis verdict. Stronger than local
         * quality demotion because it is damped minute-scale evidence measured
         * on the exact user path — but not a hard exclusion: when every relay
         * lane is down the fleet still needs a best-effort candidate. */
        val laneDownPenalty: Int = 90,
        val qualityEvidenceTtlSeconds: Long = TunnelQualityPolicy.SelectionEvidenceTtlSeconds,
        val earlyDeathEscalationPaths: Int = EarlyTunnelDeathPolicy.EscalationDistinctPaths,
        val earlyDeathEvidenceWindowSeconds: Long = EarlyTunnelDeathPolicy.EscalationEvidenceWindowSeconds,
        /** Must push the strongest primary static score clearly below the
         *  reserve's 72 so the reserve genuinely leads the next sweep once the
         *  primary class is judged shaped as a whole. */
        val earlyDeathEscalationPenalty: Int = 80,
        val throughputEvidence: ThroughputEvidenceConfig = ThroughputEvidenceConfig(),
        val pingEvidence: PingEvidenceConfig = PingEvidenceConfig(),
    )

    /** Relay ping-pool evidence. The pool gates locality only: entry RTT says
     * which physical relays are near enough to be interchangeable, never which
     * one is fast — congestion is throughput/connect evidence and dominates in
     * the score stages before the group preference is ever compared. The
     * margin combines an absolute floor with a relative share because a fixed
     * percentage of small RTTs is noise while a fixed absolute gap cannot
     * separate relays across a large country. */
    data class PingEvidenceConfig(
        val evidenceTtlSeconds: Long = 24L * 60L * 60L,
        val referenceWindowSamples: Int = 3,
        val marginAbsoluteMs: Long = 20L,
        val marginRelative: Double = 0.30,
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
        val throughputDemoted: Boolean = false,
        val costWarning: TrafficCostWarning? = null,
    )

    fun assess(record: EndpointHealthRecord?, config: Config = Config()): Assessment {
        if (record == null) {
            return Assessment(0, 0.0, 0, 0.0, hardDown = false, degraded = false)
        }
        val (connectAttempts, connectRate) = record.connectFailureRate(config.windowSize)
        val (recentAttempts, recentRate) = record.recentFailureRate(
            config.windowSize,
            // TunnelQuality has its own time-bounded penalty. Letting it also
            // behave like an ageless hard-verification failure would make the
            // documented six-hour quality penalty effectively permanent.
            excludedFailureClasses = setOf(ConnectFailureClass.TunnelQuality),
        )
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
     * all piling onto the alphabetically first one. Relay endpoints first
     * collapse to physical relay groups (entry host:port) and one group is
     * rendezvous-preferred per installation: the per-link hash alone would
     * bias the fleet towards relay boxes publishing more decoy variants,
     * because every variant competes for the same candidate seats. Null keeps
     * the legacy deterministic title ordering (tests, single-endpoint
     * deployments). The salt is local-only ordering input and must never be
     * transmitted. */
    fun rank(
        endpoints: List<Endpoint>,
        records: List<EndpointHealthRecord>,
        preferredEndpointId: String?,
        networkKey: String,
        currentEndpointId: String? = null,
        ignoreCurrentStickiness: Boolean = false,
        config: Config = Config(),
        tiebreakSalt: String? = null,
        nowEpochSeconds: Long? = null,
        ipv6Available: Boolean? = null,
        costProfile: TrafficCostProfile = TrafficCostProfile.ConnectivityFirst,
    ): List<ScoredEndpoint> {
        val network = NetworkKeyFacts.parse(networkKey)
        val healthById = records
            .filter { it.networkKey == networkKey }
            .associateBy { it.endpointId }
        fun throughputDemoted(endpointId: String): Boolean {
            val state = healthById[endpointId]?.throughputState ?: return false
            val effective = nowEpochSeconds?.let {
                ThroughputEvidenceEvaluator.effectiveState(state, it, config.throughputEvidence)
            } ?: state
            return effective.demoted
        }
        fun qualityDemoted(endpointId: String): Boolean =
            healthById[endpointId]?.qualityDegradationActive(
                nowEpochSeconds = nowEpochSeconds,
                ttlSeconds = config.qualityEvidenceTtlSeconds,
            ) == true
        val costUniverse = TrafficCostPolicy.candidateUniverse(
            endpoints = endpoints,
            costProfile = costProfile,
            entryUsable = { endpoint ->
                endpoint.protocol != TransportProtocol.Unsupported &&
                    !assess(healthById[endpoint.id], config).hardDown
            },
        )
        val selectionEndpoints = costUniverse.endpoints
        val demotedDirectPathKeys = selectionEndpoints
            .filter { it.routeClass == EndpointRouteClass.Direct && throughputDemoted(it.id) }
            .map(::transportPathKey)
            .toSet()
        val qualityDemotedPathKeys = selectionEndpoints
            .filter {
                (it.routeClass == EndpointRouteClass.Direct || it.routeClass == EndpointRouteClass.MskRelay) &&
                    qualityDemoted(it.id)
            }
            .map(::transportPathKey)
            .toSet()
        val pingPool = nowEpochSeconds?.let { now ->
            relayPingPool(selectionEndpoints, healthById, now, config.pingEvidence)
        }
        val preferredRelayGroup = selectPreferredRelayGroup(selectionEndpoints, tiebreakSalt, pingPool)
        val bestRelayPriority = selectionEndpoints
            .filter { it.routeClass == EndpointRouteClass.MskRelay && it.protocol != TransportProtocol.Unsupported }
            .maxOfOrNull { it.routePriority ?: 0 }
        val currentRelayServerDemoted = selectionEndpoints.firstOrNull { it.id == currentEndpointId }?.let { endpoint ->
            endpoint.routeClass == EndpointRouteClass.MskRelay &&
                bestRelayPriority != null &&
                (endpoint.routePriority ?: 0) < bestRelayPriority
        } == true
        // A server demotion is stronger than every form of reconnect stickiness,
        // including hysteresis against a nearby direct/static-priority score.
        // Treat the current relay as absent for ranking; health evidence still
        // applies to every candidate through the normal scoring path.
        val stickyCurrentEndpointId = currentEndpointId.takeUnless {
            ignoreCurrentStickiness || currentRelayServerDemoted
        }
        // Early-death escalation: a tunnel that verified at connect and died
        // inside the early-death window carries an EarlyTunnelDeath mark. Once
        // enough DISTINCT physical primary paths (host:port+transport+security,
        // so decoy siblings count once) died that way recently, the primary
        // class itself is suspect — every sibling passes the same one-shot
        // verification and dies the same way — so all primaries take a class
        // penalty and the reserve transport leads the next sweep. One early
        // death never escalates; it remains evidence against that path only.
        val earlyDeathPathKeys = selectionEndpoints
            .filter { TransportFailoverPolicy.isPrimaryTransport(it) }
            .filter { endpoint ->
                healthById[endpoint.id]?.events?.any { event ->
                    !event.success &&
                        event.failureClass == ConnectFailureClass.EarlyTunnelDeath &&
                        (nowEpochSeconds == null ||
                            nowEpochSeconds - event.atEpochSeconds <= config.earlyDeathEvidenceWindowSeconds)
                } == true
            }
            .map(::transportPathKey)
            .toSet()
        val earlyDeathEscalation = earlyDeathPathKeys.size >= config.earlyDeathEscalationPaths
        val scored = selectionEndpoints
            .filter { it.protocol != TransportProtocol.Unsupported }
            .filter { ipv6Available != false || it.routeId != DIRECT_IPV6_ROUTE_ID }
            .filter { cfFrontedXhttpReachableFrom(it, network.country) }
            .filter { vkturnReserveReachableFrom(it, network.country) }
            .map { endpoint ->
                val assessment = assess(healthById[endpoint.id], config)
                val reasons = mutableListOf<String>()
                val static = staticPriority(endpoint, network, ipv6Available)
                var score = static
                reasons += "static:$static"
                if (costProfile == TrafficCostProfile.ForeignTrafficSaving) {
                    if (TrafficCostPolicy.isRuEntryRelay(endpoint)) {
                        score += TrafficCostPolicy.RuEntryRelayBonus
                        reasons += "cost-ru-entry:+${TrafficCostPolicy.RuEntryRelayBonus}"
                    }
                    val decoyBonus = TrafficCostPolicy.domesticDecoyBonus(endpoint)
                    if (decoyBonus > 0) {
                        score += decoyBonus
                        reasons += "cost-decoy:+$decoyBonus"
                    }
                }
                val reserveWithPrimary = TransportFailoverPolicy.isReserveTransport(endpoint) && selectionEndpoints.any { candidate ->
                    candidate.id != endpoint.id &&
                        TransportFailoverPolicy.isPrimaryTransport(candidate) &&
                        TransportFailoverPolicy.sameExit(candidate, endpoint)
                }
                if (endpoint.id == preferredEndpointId && !reserveWithPrimary) {
                    score += config.manualPreferenceBonus
                    reasons += "manual:+${config.manualPreferenceBonus}"
                } else if (endpoint.id == preferredEndpointId) {
                    reasons += "manual-reserve:+0"
                }
                if (endpoint.id == stickyCurrentEndpointId) {
                    score += config.currentStickinessBonus
                    reasons += "current:+${config.currentStickinessBonus}"
                } else if (endpoint.id == currentEndpointId && currentRelayServerDemoted) {
                    reasons += "current-server-demoted:+0"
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
                if (earlyDeathEscalation && TransportFailoverPolicy.isPrimaryTransport(endpoint)) {
                    score -= config.earlyDeathEscalationPenalty
                    reasons += "early-death-escalation:-${config.earlyDeathEscalationPenalty}"
                }
                // REALITY decoys of one edge are independent connect-level
                // candidates but the same throughput path only while host, port
                // and outer transport are identical. tcp-reality and xhttp-reality
                // deliberately do not share this key: their traffic shapes and
                // throughput characteristics differ even on one outer endpoint.
                val pathKey = transportPathKey(endpoint)
                val throughputDemoted = throughputDemoted(endpoint.id) ||
                    (endpoint.routeClass == EndpointRouteClass.Direct && pathKey in demotedDirectPathKeys)
                if (throughputDemoted) {
                    score -= config.throughputDemotionPenalty
                    reasons += "throughput:-${config.throughputDemotionPenalty}"
                }
                val qualityDemoted = qualityDemoted(endpoint.id) ||
                    ((endpoint.routeClass == EndpointRouteClass.Direct || endpoint.routeClass == EndpointRouteClass.MskRelay) &&
                        pathKey in qualityDemotedPathKeys)
                if (qualityDemoted) {
                    score -= config.qualityDemotionPenalty
                    reasons += "quality:-${config.qualityDemotionPenalty}"
                }
                if (endpoint.laneDown) {
                    score -= config.laneDownPenalty
                    reasons += "lane-down:-${config.laneDownPenalty}"
                }
                ScoredEndpoint(
                    endpoint = endpoint,
                    score = score,
                    assessment = assessment,
                    reasons = reasons,
                    throughputDemoted = throughputDemoted,
                    costWarning = costUniverse.warning,
                )
            }
            .sortedWith(
                compareByDescending<ScoredEndpoint> { it.score }
                    .thenByDescending { it.endpoint.routePriority ?: 0 }
                    .thenBy { relayGroupOrder(it.endpoint, preferredRelayGroup) }
                    .thenBy { tiebreakKey(it.endpoint.id, tiebreakSalt) }
                    .thenBy { it.endpoint.title },
            )
            .toMutableList()
        applyHysteresis(scored, stickyCurrentEndpointId, preferredEndpointId, config)
        collapseDirectPathVariants(scored)
        collapseRelayPathVariants(scored)
        val directSlots = scored.count { it.endpoint.routeClass == EndpointRouteClass.Direct }
        val relayGroupSlots = scored
            .filter { it.endpoint.routeClass == EndpointRouteClass.MskRelay }
            .map { relayGroupKey(it.endpoint) }
            .distinct()
            .size
        val additionalDirectSlots = (directSlots - 1).coerceAtLeast(0)
        val additionalRelayGroupSlots = (minOf(relayGroupSlots, config.relayGroupsBeforeReserve) - 1)
            .coerceAtLeast(0)
        guaranteeReserveSeat(scored, additionalDirectSlots + additionalRelayGroupSlots)
        val window = scored.take(
            config.baseCandidates + additionalDirectSlots + additionalRelayGroupSlots,
        ).toMutableList()
        // A reserve transport that scores below the whole window is still the
        // documented last-resort fallback and must stay reachable: appending it
        // preserves "tried last" ordering without displacing scored candidates.
        scored.drop(window.size)
            .filter { TransportFailoverPolicy.isReserveTransport(it.endpoint) && !it.assessment.hardDown }
            .forEach { window += it }
        return window
    }

    /** A reserve transport must be reachable within the candidate window even
     * when several same-transport primaries exist. Otherwise a long relay
     * inventory could consume the whole attempt budget before the alternate
     * transport is ever tried. The reserve may score higher naturally; this
     * only guarantees that it is never buried below the tail slot that belongs
     * to it after independent direct slots and the guaranteed sibling-relay
     * seat take their own seats. */
    private fun guaranteeReserveSeat(scored: MutableList<ScoredEndpoint>, additionalPrimarySlots: Int) {
        val reserveSeatIndex = 2 + additionalPrimarySlots
        if (scored.size <= reserveSeatIndex) return
        val reserveIndex = scored.indexOfFirst { TransportFailoverPolicy.isReserveTransport(it.endpoint) }
        if (reserveIndex < 0 || reserveIndex <= reserveSeatIndex || scored[reserveIndex].assessment.hardDown) return
        val reserve = scored.removeAt(reserveIndex)
        scored.add(reserveSeatIndex, reserve)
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
        if ((leader.endpoint.routePriority ?: 0) > (current.endpoint.routePriority ?: 0)) return
        if (leader.score - current.score < config.hysteresisMargin) {
            scored.removeAt(currentIndex)
            scored.add(0, current)
        }
    }

    /** Physical relay groups are keyed by entry host:port because the SNI
     *  decoy variants of one relay box share exactly that outer address.
     *  Rendezvous choice: the group with the highest hash of salt+group key
     *  wins among the currently best-priority relays. Relay inventory churn
     *  therefore remaps only the clients whose group entered or left the
     *  inventory — adding a third relay moves roughly a third of the fleet
     *  instead of reshuffling everyone, and shrinking back restores the
     *  previous assignment. Weights are deliberately equal for now: the
     *  overload signal is the server demotion priority, and capacity-aware
     *  weighting needs a dedicated subscription marker rather than a hash
     *  input the server cannot influence. */
    private fun selectPreferredRelayGroup(
        endpoints: List<Endpoint>,
        salt: String?,
        pingPool: Set<String>? = null,
    ): String? {
        if (salt == null) return null
        val relays = endpoints.filter {
            it.routeClass == EndpointRouteClass.MskRelay && it.protocol != TransportProtocol.Unsupported
        }
        if (relays.size < 2) return null
        val bestPriority = relays.maxOf { it.routePriority ?: 0 }
        var groups = relays
            .filter { (it.routePriority ?: 0) == bestPriority }
            .map(::relayGroupKey)
            .distinct()
        if (groups.size < 2) return null
        // The size guard belongs before the pool filter: a pool narrowed to one
        // nearby group must still pin that group, otherwise excluding the far
        // relay would silently dissolve the preference into the per-link hash.
        if (pingPool != null) {
            val pooled = groups.filter { it in pingPool }
            if (pooled.isNotEmpty()) groups = pooled
        }
        return groups.maxByOrNull { tiebreakKey(it, salt) }
    }

    /** Physical relay groups close enough to the nearest one to be treated as
     * interchangeable for locality. Groups without any ping evidence stay
     * eligible (fail-open): missing measurements must not shrink the failover
     * inventory, and the coverage prober fills them in within an hour while the
     * app is open. Returns null when no group has evidence at all, which keeps
     * the pre-pool rendezvous behavior byte-identical for fresh installations.
     * The representative RTT is the median of the newest samples — smoothing
     * IS the flap protection: a one-off queued probe cannot evict a group that
     * a consecutive-count state machine would have to remember across calls. */
    private fun relayPingPool(
        endpoints: List<Endpoint>,
        healthById: Map<String, EndpointHealthRecord>,
        nowEpochSeconds: Long,
        config: PingEvidenceConfig,
    ): Set<String>? {
        val relays = endpoints.filter {
            it.routeClass == EndpointRouteClass.MskRelay && it.protocol != TransportProtocol.Unsupported
        }
        if (relays.size < 2) return null
        val bestPriority = relays.maxOf { it.routePriority ?: 0 }
        val tier = relays.filter { (it.routePriority ?: 0) == bestPriority }
        val rttByGroup = mutableMapOf<String, Long>()
        val allGroups = tier.map(::relayGroupKey).distinct()
        for (group in allGroups) {
            val samples = tier
                .filter { relayGroupKey(it) == group }
                .flatMap { healthById[it.id]?.pingSamples ?: emptyList() }
                .filter { nowEpochSeconds - it.atEpochSeconds <= config.evidenceTtlSeconds }
                .sortedBy { it.atEpochSeconds }
                .takeLast(config.referenceWindowSamples)
                .map { it.rttMs }
                .filter { it > 0L }
                .sorted()
            if (samples.isEmpty()) continue
            val middle = samples.size / 2
            rttByGroup[group] = if (samples.size % 2 == 1) {
                samples[middle]
            } else {
                (samples[middle - 1] + samples[middle]) / 2L
            }
        }
        if (rttByGroup.isEmpty()) return null
        val best = rttByGroup.values.min()
        val margin = maxOf(config.marginAbsoluteMs, (best * config.marginRelative).toLong())
        return allGroups.filter { group ->
            val rtt = rttByGroup[group] ?: return@filter true
            rtt <= best + margin
        }.toSet()
    }

    private fun relayGroupKey(endpoint: Endpoint): String =
        endpoint.server.lowercase() + ":" + endpoint.port

    /** Throughput/quality path identity. Decoy variants differ only in TLS/SNI
     * camouflage and therefore share this key, while tcp-reality and
     * xhttp-reality may share a relay or edge host:port without being the same
     * traffic shape. Transport belongs in quality/throughput evidence even
     * though the physical candidate slot itself remains host:port keyed. */
    private fun transportPathKey(endpoint: Endpoint): String =
        relayGroupKey(endpoint) + "|" + endpoint.transport.lowercase() + "|" + endpoint.security.lowercase()

    /** Comparator stage between the server priority and the per-endpoint hash:
     *  the installation's rendezvous-preferred physical relay group sorts
     *  ahead of other relay groups inside the same priority tier. Server
     *  demotion still dominates because it moves the whole group to a lower
     *  routePriority tier before this stage is ever compared. Non-relay
     *  endpoints compare equal here so direct/reserve ordering is untouched. */
    private fun relayGroupOrder(endpoint: Endpoint, preferredRelayGroup: String?): Int {
        if (preferredRelayGroup == null || endpoint.routeClass != EndpointRouteClass.MskRelay) return 0
        return if (relayGroupKey(endpoint) == preferredRelayGroup) 0 else 1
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

    private fun staticPriority(endpoint: Endpoint, network: NetworkKeyFacts, ipv6Available: Boolean?): Int {
        if (TransportFailoverPolicy.isVkturnCandidateId(endpoint.id)) {
            // Both carriers stay below every other transport class, but the
            // direct path is the cheaper connect (no harvest, no relay,
            // lower latency) and fails fast where filtered — so it sorts
            // deterministically ahead of the relayed one instead of leaving
            // the order to the per-install hash tiebreak.
            return if (TransportFailoverPolicy.vkturnCarrierSuffix(endpoint.id) == "directudp") 51 else 50
        }
        // The typed network input deliberately reaches the policy boundary as
        // one model: stage-2 cost rules need transport and country together,
        // while ConnectivityFirst still consumes only the country exactly as
        // the legacy inline regex did.
        return staticPriorityByClass(endpoint, network.country, ipv6Available)
    }

    private fun staticPriorityByClass(
        endpoint: Endpoint,
        networkCountry: String?,
        ipv6Available: Boolean?,
    ): Int = when (endpoint.routeClass) {
        EndpointRouteClass.Direct -> directPriority(endpoint, networkCountry, ipv6Available)
        EndpointRouteClass.MskRelay -> relayPriority(endpoint, networkCountry)
        EndpointRouteClass.XhttpFallback -> 72
        EndpointRouteClass.Unknown -> when (endpoint.protocol) {
            TransportProtocol.VlessXhttp -> 72
            TransportProtocol.VlessReality, TransportProtocol.VlessTls ->
                if (isMskLike(endpoint)) relayPriority(endpoint, networkCountry) else 110
            else -> 50
        }
    }

    /** Relay locality decides whether the relay is the first indirect
     * candidate or yields to the Cloudflare reserve. The explicit
     * `plexus-geo` entry country wins when the server publishes it: a relay
     * in the network's own country fronts local censorship, a relay anywhere
     * else is a non-local detour. Unknown-country networks keep the
     * Russian-fronting assumption because an unreported country is most
     * likely a Russian network hiding it. Pre-marker subscriptions carry no
     * entry country and fall back to the legacy Russian-fronting behavior —
     * name heuristics must not grow for relays in other countries. */
    private fun relayPriority(endpoint: Endpoint, networkCountry: String?): Int {
        val entryCountry = endpoint.entryCountry
        val base = if (entryCountry != null && networkCountry != null) {
            if (entryCountry == networkCountry) 100 else 70
        } else {
            relayPriority(isRussia = networkCountry == null || networkCountry == "ru")
        }
        return base - xhttpRealityPenalty(endpoint)
    }

    private fun relayPriority(isRussia: Boolean): Int = if (isRussia) 100 else 70

    /** The direct decoys of one v4 host:port collapse into one direct slot
     * downstream — their scores only decide WHICH decoy is tried first. The v6
     * entry is a different outer host and therefore an independent physical
     * path: on Russian or unknown-country networks with proven global IPv6 it
     * leads because it bypasses both the v4-only TSPU block and the relay hop;
     * elsewhere it stays a middle direct candidate behind the healthy primary
     * v4 path. A v4-only network filters the route before scoring, so it never
     * pays connect attempts or failure noise for an address family it cannot
     * dial. */
    private fun directPriority(endpoint: Endpoint, networkCountry: String?, ipv6Available: Boolean?): Int {
        val ruNetwork = networkCountry == null || networkCountry == "ru"
        return when (endpoint.routeId) {
            "reality-ru" -> if (ruNetwork) 112 else 108
            "reality" -> if (ruNetwork) 108 else 112
            DIRECT_IPV6_ROUTE_ID -> if (ipv6Available == true && ruNetwork) 116 else 110
            else -> 110
        } - xhttpRealityPenalty(endpoint)
    }

    /** The Cloudflare-fronted xhttp reserve is physically dead inside Russia:
     * RU censorship blocks the Cloudflare edge itself at connect level
     * (availability telemetry shows ConnectTimeout even from home ISPs, zero
     * successes across the fleet), so electing it there only taxes every
     * cascade with dead timeouts. Russian networks — and unknown-country
     * networks, which are most likely Russian networks hiding the country —
     * drop the family from candidacy entirely; elsewhere it stays the last
     * reserve because the same path verifies healthy from non-Russian
     * networks. The family is exactly the xhttp shape without reality
     * camouflage: xhttp-reality siblings ride the direct/relay classes and
     * are never filtered here. */
    private fun cfFrontedXhttpReachableFrom(endpoint: Endpoint, networkCountry: String?): Boolean {
        val cfFronted = endpoint.routeClass == EndpointRouteClass.XhttpFallback ||
            (
                endpoint.protocol == TransportProtocol.VlessXhttp &&
                    !endpoint.security.equals("reality", ignoreCase = true)
                )
        if (!cfFronted) return true
        return networkCountry != null && networkCountry != "ru"
    }

    /** Whether vkturn candidates may be synthesized at all on one network.
     * The platform layer uses this gate before adding synthetic candidates so
     * they inflate neither the candidate window nor the attempt budget. */
    fun vkturnReserveEligibleOnNetwork(networkKey: String): Boolean =
        vkturnReserveCountryEligible(NetworkKeyFacts.parse(networkKey).country)

    /** VKTurn is the Russia-oriented reserve: known foreign networks must not
     * send even connect-level traffic through VK infrastructure because the
     * Cloudflare-fronted xhttp path is their intended reserve. Unknown-country
     * networks stay on the Russian-conservative side of the split, exactly as
     * in the relay/v6/CF rules. */
    private fun vkturnReserveReachableFrom(endpoint: Endpoint, networkCountry: String?): Boolean {
        val vkturn = endpoint.protocol == TransportProtocol.AmneziaWg ||
            TransportFailoverPolicy.isVkturnCandidateId(endpoint.id)
        return !vkturn || vkturnReserveCountryEligible(networkCountry)
    }

    private fun vkturnReserveCountryEligible(networkCountry: String?): Boolean =
        networkCountry == null || networkCountry == "ru"

    /** xhttp-reality is an additive escape transport, not the fresh-network
     * default: the established tcp-reality shape keeps its small static lead
     * until connect/throughput evidence says otherwise. The penalty is only
     * large enough to order the transport inside the same class, never to push
     * it behind the next route class. */
    private fun xhttpRealityPenalty(endpoint: Endpoint): Int =
        if (endpoint.protocol == TransportProtocol.VlessXhttp &&
            endpoint.security.equals("reality", ignoreCase = true)
        ) {
            4
        } else {
            0
        }

    /** Direct endpoints sharing server:port are camouflage or transport
     * variants of the same direct path, not independent paths. Keep only the
     * best-scored one in the ranked window — the orchestrator can still reach
     * a dropped sibling through the full endpoint list when verification
     * fails. Without this collapse decoy/transport inventory would consume
     * the whole candidate window and starve the relay fallback the user model
     * requires. */
    private fun collapseDirectPathVariants(scored: MutableList<ScoredEndpoint>) {
        val seen = mutableSetOf<String>()
        val iterator = scored.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val endpoint = item.endpoint
            if (endpoint.routeClass != EndpointRouteClass.Direct) continue
            val key = relayGroupKey(endpoint)
            if (!seen.add(key)) iterator.remove()
        }
    }

    /** Relay variants share the same outer relay host:port and therefore are
     * not independent physical failover paths, whether they differ in SNI
     * camouflage or in tcp/xhttp transport. Keep only the best-scored
     * representative per relay box in the ranked window. The orchestrator can
     * still retry alternates of that box after a verification/TLS failure,
     * but the candidate seats are reserved for sibling physical relays before
     * the reserve transport. */
    private fun collapseRelayPathVariants(scored: MutableList<ScoredEndpoint>) {
        val seen = mutableSetOf<String>()
        val iterator = scored.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val endpoint = item.endpoint
            if (endpoint.routeClass != EndpointRouteClass.MskRelay) continue
            if (!seen.add(relayGroupKey(endpoint))) iterator.remove()
        }
    }

    private fun isMskLike(endpoint: Endpoint): Boolean {
        val title = endpoint.title.lowercase()
        return "moscow" in title || "msk" in title || "ru-exit" in title
    }
}
