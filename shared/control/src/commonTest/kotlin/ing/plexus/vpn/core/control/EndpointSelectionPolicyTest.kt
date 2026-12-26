package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EndpointSelectionPolicyTest {
    private val network = "wifi:test"
    private val foreignNetwork = "wifi:test;cc=de"

    @Test
    fun connectLevelFailureRateDominatesStaticRelayPreference() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        repeat(7) {
            health.recordConnectSuccess(msk.id, network, 180)
            now++
        }
        repeat(3) {
            health.recordConnectFailure(msk.id, network, ConnectFailureClass.ConnectTimeout)
            now++
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(listOf(direct.id, msk.id), ranked.map { it.endpoint.id })
        assertEquals(10, ranked.first { it.endpoint.id == msk.id }.assessment.connectAttempts)
        assertEquals(0.3, ranked.first { it.endpoint.id == msk.id }.assessment.connectFailureRate, 0.0001)
    }

    @Test
    fun freshNetworkPrefersDirectBeforeRelay() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(listOf(direct.id, msk.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun russianNetworksDropTheCloudflareReserveFromCandidacy() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(reserve, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:home;cc=ru",
        )

        assertEquals(listOf(relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun unknownCountryNetworksDropTheCloudflareReserveFromCandidacy() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(reserve, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:unlabeled",
        )

        assertEquals(listOf(relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun foreignNetworksKeepTheCloudflareReserveInCandidacy() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:hotel;cc=de",
        )

        assertTrue(ranked.any { it.endpoint.id == reserve.id })
    }

    @Test
    fun foreignNetworksDropTheVkturnReserveFromCandidacy() {
        val cfReserve = endpoint(
            "cf-reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )
        val vkturn = endpoint(
            "finland:vkturn@turn",
            EndpointRouteClass.Unknown,
            title = "Finland",
            protocol = TransportProtocol.AmneziaWg,
            server = "",
            port = 0,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(vkturn, cfReserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:hotel;cc=de",
        )

        assertTrue(ranked.any { it.endpoint.id == cfReserve.id })
        assertFalse(ranked.any { it.endpoint.id == vkturn.id })
    }

    @Test
    fun russianAndUnknownCountryNetworksKeepTheVkturnReserveInCandidacy() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        val vkturn = endpoint(
            "finland:vkturn@turn",
            EndpointRouteClass.Unknown,
            title = "Finland",
            protocol = TransportProtocol.AmneziaWg,
            server = "",
            port = 0,
        )

        listOf("wifi:home;cc=ru", "wifi:unlabeled").forEach { networkKey ->
            val ranked = EndpointSelectionPolicy.rank(
                endpoints = listOf(vkturn, direct),
                records = emptyList(),
                preferredEndpointId = null,
                networkKey = networkKey,
            )

            assertTrue(
                ranked.any { it.endpoint.id == vkturn.id },
                "vkturn stays the RU-side reserve on $networkKey",
            )
        }
    }

    @Test
    fun xhttpRealitySiblingsAreNeverGeoFiltered() {
        val xhttpReality = endpoint(
            "direct-xhttp",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "edge.example",
            routeId = "xhttp-reality",
            transport = "xhttp",
            security = "reality",
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(xhttpReality),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:home;cc=ru",
        )

        assertEquals(listOf(xhttpReality.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun foreignNetworkDoesNotTreatTheRussianRelayAsLocal() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:hotel;cc=de",
        )

        assertEquals(listOf(reserve.id, relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun connectivityFirstIsByteIdenticalWhenPassedExplicitly() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )
        val endpoints = listOf(direct, relay, reserve)

        val implicit = EndpointSelectionPolicy.rank(
            endpoints = endpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )
        val explicit = EndpointSelectionPolicy.rank(
            endpoints = endpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
            costProfile = TrafficCostProfile.ConnectivityFirst,
        )

        assertEquals(implicit, explicit)
    }

    @Test
    fun foreignTrafficSavingFiltersForeignEntriesWhileARuRelayIsUsable() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertEquals(listOf(relay.id), ranked.map { it.endpoint.id })
        assertEquals(null, ranked.single().costWarning)
    }

    @Test
    fun foreignTrafficSavingPrefersRuEntryRelaysEvenOnAForeignNetwork() {
        val ruRelay = endpoint(
            "ru-relay",
            EndpointRouteClass.MskRelay,
            title = "Finland",
            server = "ru-relay.example",
            entryCountry = "ru",
        )
        val deRelay = endpoint(
            "de-relay",
            EndpointRouteClass.MskRelay,
            title = "Finland",
            server = "de-relay.example",
            entryCountry = "de",
        )
        val endpoints = listOf(ruRelay, deRelay)

        val connectivity = EndpointSelectionPolicy.rank(
            endpoints = endpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=de",
        )
        val saving = EndpointSelectionPolicy.rank(
            endpoints = endpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=de",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertEquals(deRelay.id, connectivity.first().endpoint.id)
        assertEquals(ruRelay.id, saving.first().endpoint.id)
    }

    @Test
    fun foreignTrafficSavingPrefersDomesticDecoysInsideOneRelayGroup() {
        val foreign = endpoint(
            "relay-foreign",
            EndpointRouteClass.MskRelay,
            title = "Finland",
            server = "relay.example",
            routeId = "reality-msk",
        )
        val vk = endpoint(
            "relay-vk",
            EndpointRouteClass.MskRelay,
            title = "Finland",
            server = "relay.example",
            routeId = "reality-msk-vk",
            entryCountry = "ru",
        )
        val selfsteal = endpoint(
            "relay-selfsteal",
            EndpointRouteClass.MskRelay,
            title = "Finland",
            server = "relay.example",
            routeId = "reality-msk-selfsteal",
            entryCountry = "ru",
        )

        val withVk = EndpointSelectionPolicy.rank(
            endpoints = listOf(foreign, vk),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )
        val withSelfsteal = EndpointSelectionPolicy.rank(
            endpoints = listOf(foreign, vk, selfsteal),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertEquals(listOf(vk.id), withVk.map { it.endpoint.id })
        assertEquals(listOf(selfsteal.id), withSelfsteal.map { it.endpoint.id })
    }

    @Test
    fun foreignTrafficSavingCarriesWarningWhenOnlyForeignEntriesExist() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertEquals(setOf(direct.id), ranked.map { it.endpoint.id }.toSet())
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.all { it.costWarning == TrafficCostWarning.OnlyForeignEntriesHealthy })
    }

    @Test
    fun foreignTrafficSavingFallsBackWithWarningWhenTheRuRelayIsHardDown() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(relay.id, "cellular:test;cc=ru", ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
        assertTrue(ranked.all { it.costWarning == TrafficCostWarning.OnlyForeignEntriesHealthy })
    }

    @Test
    fun foreignTrafficSavingDoesNotClaimHealthyForeignEntriesWhenTheyAreHardDownToo() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(direct.id, "cellular:test;cc=ru", ConnectFailureClass.ConnectTimeout)
            health.recordConnectFailure(relay.id, "cellular:test;cc=ru", ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = "cellular:test;cc=ru",
            costProfile = TrafficCostProfile.ForeignTrafficSaving,
        )

        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.all { it.costWarning == null })
    }

    @Test
    fun stableDirectFailureMemoryPrefersTheRelayOnThatNetwork() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(direct.id, network, ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, msk),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(msk.id, ranked.first().endpoint.id)
    }

    @Test
    fun perNetworkHealthDoesNotLeakIntoAnotherNetwork() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        repeat(4) { health.recordConnectFailure(msk.id, "wifi:home", ConnectFailureClass.ConnectTimeout) }

        val cellularRank = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = "cellular",
        )

        assertEquals(0, cellularRank.single().assessment.connectAttempts)
        assertEquals(0.0, cellularRank.single().assessment.connectFailureRate, 0.0001)
    }

    @Test
    fun reconnectHysteresisKeepsCurrentEndpointWhenChallengerIsOnlySlightlyBetter() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        health.recordPassiveSuccess(direct.id, network, 1_500)
        health.recordPassiveSuccess(msk.id, network, 200)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = direct.id,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
    }

    @Test
    fun serverPriorityPromotionOverridesCurrentEndpointStickiness() {
        val demoted = endpoint(
            "relay-demoted",
            EndpointRouteClass.MskRelay,
            title = "relay-demoted",
            server = "relay-a.example",
            routePriority = 50,
        )
        val healthy = endpoint(
            "relay-healthy",
            EndpointRouteClass.MskRelay,
            title = "relay-healthy",
            server = "relay-b.example",
            routePriority = 100,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(demoted, healthy),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = demoted.id,
        )

        assertEquals(healthy.id, ranked.first().endpoint.id,
            "a healthy sibling must pull the next reconnect away from a server-demoted relay")
    }

    @Test
    fun serverPriorityDemotionAlsoOverridesHysteresisAgainstDirect() {
        val demoted = endpoint(
            "relay-demoted",
            EndpointRouteClass.MskRelay,
            title = "relay-demoted",
            server = "relay-a.example",
            routePriority = 50,
        )
        val healthy = endpoint(
            "relay-healthy",
            EndpointRouteClass.MskRelay,
            title = "relay-healthy",
            server = "relay-b.example",
            routePriority = 100,
        )
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(demoted, healthy, direct),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = demoted.id,
        )

        assertEquals(direct.id, ranked.first().endpoint.id,
            "the demotion must disable hysteresis too; a close static score must not pin the dead priority tier")
    }

    @Test
    fun relayRecoveryDoesNotFailBackWhileTheBackupRelayIsHealthy() {
        val primary = endpoint(
            "relay-primary",
            EndpointRouteClass.MskRelay,
            title = "relay-primary",
            server = "relay-a.example",
            routePriority = 100,
        )
        val backup = endpoint(
            "relay-backup",
            EndpointRouteClass.MskRelay,
            title = "relay-backup",
            server = "relay-b.example",
            routePriority = 100,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(primary, backup),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = backup.id,
        )

        assertEquals(backup.id, ranked.first().endpoint.id,
            "restoring the old relay's priority must not flap a healthy fail-forward client back")
    }

    @Test
    fun softRebalanceRankingIgnoresCurrentEndpointStickiness() {
        val primary = endpoint(
            "relay-primary",
            EndpointRouteClass.MskRelay,
            title = "relay-a",
            server = "relay-a.example",
            routePriority = 100,
        )
        val backup = endpoint(
            "relay-backup",
            EndpointRouteClass.MskRelay,
            title = "relay-b",
            server = "relay-b.example",
            routePriority = 100,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(primary, backup),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = backup.id,
            ignoreCurrentStickiness = true,
        )

        assertEquals(primary.id, ranked.first().endpoint.id,
            "a deliberate rebalance reconnect must be allowed to re-evaluate the rendezvous assignment")
    }

    @Test
    fun manualPreferenceOverridesCurrentEndpointStickiness() {
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = emptyList(),
            preferredEndpointId = direct.id,
            networkKey = network,
            currentEndpointId = msk.id,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
    }

    @Test
    fun reconnectHysteresisYieldsWhenCurrentEndpointIsClearlyWorse() {
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { 100 })
        val msk = endpoint("msk", EndpointRouteClass.MskRelay, title = "Moscow")
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        repeat(3) { health.recordConnectFailure(direct.id, network, ConnectFailureClass.ConnectTimeout) }
        repeat(7) { health.recordConnectSuccess(direct.id, network, 200) }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(msk, direct),
            records = health.all(),
            preferredEndpointId = msk.id,
            networkKey = network,
            currentEndpointId = direct.id,
        )

        assertEquals(msk.id, ranked.first().endpoint.id)
    }

    @Test
    fun equalScoreEndpointsKeepStableOrderForTheSameSalt() {
        val relays = (1..4).map {
            endpoint("r$it", EndpointRouteClass.MskRelay, title = "relay-$it", server = "relay-$it.example")
        }
        val first = EndpointSelectionPolicy.rank(
            endpoints = relays,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-a",
        ).map { it.endpoint.id }
        val second = EndpointSelectionPolicy.rank(
            endpoints = relays.shuffled(),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-a",
        ).map { it.endpoint.id }
        assertEquals(first, second)
    }

    @Test
    fun equalScoreEndpointsSpreadAcrossTheFleet() {
        val relays = (1..4).map {
            endpoint("r$it", EndpointRouteClass.MskRelay, title = "relay-$it", server = "relay-$it.example")
        }
        val leaders = (1..40).map { index ->
            EndpointSelectionPolicy.rank(
                endpoints = relays,
                records = emptyList(),
                preferredEndpointId = null,
                networkKey = network,
                tiebreakSalt = "installation-$index",
            ).first().endpoint.id
        }.toSet()
        assert(leaders.size > 1) { "fleet converged on a single leader: $leaders" }
    }

    @Test
    fun nullSaltKeepsDeterministicTitleOrdering() {
        val relays = listOf(
            endpoint("r1", EndpointRouteClass.MskRelay, title = "relay-d", server = "relay-d.example"),
            endpoint("r2", EndpointRouteClass.MskRelay, title = "relay-b", server = "relay-b.example"),
        )
        val ranked = EndpointSelectionPolicy.rank(
            endpoints = relays,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )
        assertEquals(listOf("relay-b", "relay-d"), ranked.map { it.endpoint.title })
    }

    @Test
    fun explicitServerPriorityWinsBeforeTheHashTiebreak() {
        val low = endpoint("low", EndpointRouteClass.MskRelay, title = "relay-a", server = "relay-a.example", routePriority = 50)
        val high = endpoint("high", EndpointRouteClass.MskRelay, title = "relay-z", server = "relay-z.example", routePriority = 100)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(low, high),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-2",
        )

        assertEquals(listOf(high.id, low.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun mixedServerPriorityPresenceUsesZeroAsTheAbsentBaseline() {
        val high = endpoint("high", EndpointRouteClass.MskRelay, title = "relay-z", server = "relay-z.example", routePriority = 100)
        val medium = endpoint("medium", EndpointRouteClass.MskRelay, title = "relay-y", server = "relay-y.example", routePriority = 50)
        val absent = endpoint("absent", EndpointRouteClass.MskRelay, title = "relay-a", server = "relay-a.example")
        val negative = endpoint("negative", EndpointRouteClass.MskRelay, title = "relay-b", server = "relay-b.example", routePriority = -10)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(absent, negative, medium, high),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            config = EndpointSelectionPolicy.Config(baseCandidates = 4),
        )

        assertEquals(listOf(high.id, medium.id, absent.id, negative.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun localThroughputDemotionWinsOverHigherServerPriority() {
        val slow = endpoint("slow", EndpointRouteClass.MskRelay, title = "Finland", server = "relay-slow.example", routePriority = 100)
        val fast = endpoint("fast", EndpointRouteClass.MskRelay, title = "Finland", server = "relay-fast.example", routePriority = 50)
        val now = 10_000L
        val records = listOf(throughputRecord(slow.id, network, demotedAt = now))

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(slow, fast),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = now,
        )

        assertEquals(listOf(fast.id, slow.id), ranked.map { it.endpoint.id })
        assertEquals(true, ranked.first { it.endpoint.id == slow.id }.throughputDemoted)
    }

    @Test
    fun throughputDemotionOvercomesTheStaticDirectPreference() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val now = 10_000L
        val records = listOf(throughputRecord(direct.id, "wifi:test;cc=ru", demotedAt = now))

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = records,
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
            nowEpochSeconds = now,
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
    }

    @Test
    fun directDecoyThroughputDemotionAppliesToTheSharedEdgePath() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val now = 10_000L
        val records = listOf(throughputRecord(directRu.id, "wifi:test;cc=ru", demotedAt = now))

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu, relay),
            records = records,
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
            nowEpochSeconds = now,
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
        assertEquals(true, ranked.first { it.endpoint.routeClass == EndpointRouteClass.Direct }.throughputDemoted)
    }

    @Test
    fun hardConnectivityFailureOutranksThroughputDemotion() {
        val slowButConnectable = endpoint("slow", EndpointRouteClass.MskRelay, title = "Finland", server = "slow.example")
        val hardDown = endpoint("down", EndpointRouteClass.MskRelay, title = "Finland", server = "down.example")
        val now = 10_000L
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { now })
        repeat(4) {
            health.recordConnectFailure(hardDown.id, network, ConnectFailureClass.ConnectTimeout)
        }
        val records = health.all() + throughputRecord(slowButConnectable.id, network, demotedAt = now)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(hardDown, slowButConnectable),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = now,
        )

        assertEquals(slowButConnectable.id, ranked.first().endpoint.id)
    }

    @Test
    fun expiredThroughputDemotionDoesNotPenalizeOrdering() {
        val expired = endpoint("expired", EndpointRouteClass.MskRelay, title = "Finland", routePriority = 100)
        val sibling = endpoint("sibling", EndpointRouteClass.MskRelay, title = "Finland", routePriority = 50)
        val now = 10_000L
        val evidence = ThroughputEvidenceConfig()
        val records = listOf(
            throughputRecord(
                expired.id,
                network,
                demotedAt = now - evidence.evidenceTtlSeconds - 1,
            ),
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(sibling, expired),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = now,
        )

        assertEquals(expired.id, ranked.first().endpoint.id)
        assertEquals(false, ranked.first { it.endpoint.id == expired.id }.throughputDemoted)
    }

    @Test
    fun throughputDemotionDoesNotLeakAcrossNetworks() {
        val candidate = endpoint("candidate", EndpointRouteClass.MskRelay, title = "Finland")
        val records = listOf(throughputRecord(candidate.id, "wifi:other;cc=ru", demotedAt = 10_000L))

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(candidate),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = 10_000L,
        )

        assertEquals(false, ranked.single().throughputDemoted)
    }

    @Test
    fun manualReservePreferenceDoesNotOverrideAPrimaryOfTheSameExit() {
        val primary = endpoint("primary", EndpointRouteClass.Direct, title = "Finland")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(primary, reserve),
            records = emptyList(),
            preferredEndpointId = reserve.id,
            networkKey = foreignNetwork,
        )

        assertEquals(primary.id, ranked.first().endpoint.id)
        assertEquals(listOf("manual-reserve:+0"), ranked.first { it.endpoint.id == reserve.id }.reasons.filter { it.startsWith("manual") })
    }

    @Test
    fun reserveTransportIsNeverBuriedOutsideTheCandidateWindow() {
        val primaries = (1..3).map {
            endpoint("primary-$it", EndpointRouteClass.Direct, title = "Finland", server = "edge-$it.example")
        }
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = primaries + reserve,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = foreignNetwork,
        )

        assertEquals(4, ranked.size)
        assertEquals(reserve.id, ranked.last().endpoint.id)
    }

    @Test
    fun hardDownReserveTransportDoesNotGetAGuaranteedSeat() {
        val primaries = (1..3).map {
            endpoint("primary-$it", EndpointRouteClass.Direct, title = "Finland", server = "edge-$it.example")
        }
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { 100 })
        repeat(4) {
            health.recordConnectFailure(reserve.id, foreignNetwork, ConnectFailureClass.ConnectTimeout)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = primaries + reserve,
            records = health.all(),
            preferredEndpointId = null,
            networkKey = foreignNetwork,
        )

        assertEquals(4, ranked.size)
        assertEquals(reserve.id, ranked.last().endpoint.id)
    }

    @Test
    fun directDecoyVariantsCollapseIntoOneSlotAndKeepTheRelayInWindow() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "cdn.example",
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu, relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = foreignNetwork,
        )

        assertEquals(3, ranked.size, "the second decoy must not consume a candidate slot")
        assertEquals(listOf(direct.id, reserve.id, relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun tcpAndXhttpRealityOnOneDirectEntryShareOneSlotWithTcpFirstByDefault() {
        val tcp = endpoint(
            "direct-tcp",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.VlessReality,
            server = "edge.example",
            routeId = "reality-ru",
            transport = "tcp",
            security = "reality",
        )
        val xhttp = endpoint(
            "direct-xhttp",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "edge.example",
            routeId = "xhttp-reality",
            transport = "xhttp",
            security = "reality",
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(tcp, xhttp),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )

        assertEquals(listOf(tcp.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun throughputDemotionDoesNotCrossContaminateTransportsOnOneOuterEndpoint() {
        val tcp = endpoint(
            "direct-tcp",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.VlessReality,
            server = "edge.example",
            routeId = "reality-ru",
            transport = "tcp",
            security = "reality",
        )
        val xhttp = endpoint(
            "direct-xhttp",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "edge.example",
            routeId = "xhttp-reality",
            transport = "xhttp",
            security = "reality",
        )
        val now = 10_000L
        val records = listOf(throughputRecord(tcp.id, "wifi:test;cc=ru", demotedAt = now))

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(tcp, xhttp),
            records = records,
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
            nowEpochSeconds = now,
        )

        assertEquals(listOf(xhttp.id), ranked.map { it.endpoint.id })
        assertEquals(false, ranked.single().throughputDemoted)
    }

    @Test
    fun unsupportedEndpointsNeverEnterTheRankedFailoverWindow() {
        val unsupported = endpoint(
            "unsupported",
            EndpointRouteClass.Direct,
            title = "Finland",
            protocol = TransportProtocol.Unsupported,
        )
        val supported = endpoint("supported", EndpointRouteClass.Direct, title = "Finland")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(unsupported, supported),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
        )

        assertEquals(listOf(supported.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun v6DirectEntryKeepsItsOwnCandidateSlotBecauseTheOuterHostDiffers() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", server = "vpn.example", routeId = "reality")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, title = "Finland", server = "v6.example", routeId = "reality-v6")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, v6, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )

        assertTrue(ranked.map { it.endpoint.id }.containsAll(listOf(direct.id, v6.id)),
            "the address-family entry is an independent physical path and must not collapse into the v4 decoy slot")
    }

    @Test
    fun v6DirectEntryIsFilteredOutOnV4OnlyNetworks() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", server = "vpn.example", routeId = "reality")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, title = "Finland", server = "v6.example", routeId = "reality-v6")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, v6, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
            ipv6Available = false,
        )

        assertFalse(ranked.any { it.endpoint.id == v6.id },
            "a v4-only network must not pay probe or failover noise for an address family it cannot dial")
    }

    @Test
    fun v6DirectEntryLeadsRussianNetworksWhenIpv6IsAvailable() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", server = "vpn.example", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", server = "vpn.example", routeId = "reality-ru")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, title = "Finland", server = "v6.example", routeId = "reality-v6")
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu, v6, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "cellular:tele2;cc=ru",
            ipv6Available = true,
        )

        assertEquals(v6.id, ranked.first().endpoint.id,
            "on Russian v6-capable networks the direct v6 path bypasses both the blocked v4 entry and the relay")
    }

    @Test
    fun v6DirectEntryStaysBehindThePrimaryV4PathOnForeignNetworks() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", server = "vpn.example", routeId = "reality")
        val v6 = endpoint("direct-v6", EndpointRouteClass.Direct, title = "Finland", server = "v6.example", routeId = "reality-v6")

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(v6, direct),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=de",
            ipv6Available = true,
        )

        assertEquals(listOf(direct.id, v6.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun twoPhysicalEdgesKeepOneDirectSlotEach() {
        val edgeA = endpoint("edge-a", EndpointRouteClass.Direct, title = "Finland", server = "edge-a.example", routeId = "reality", routePriority = 90)
        val edgeARu = endpoint("edge-a-ru", EndpointRouteClass.Direct, title = "Finland", server = "edge-a.example", routeId = "reality-ru", routePriority = 90)
        val edgeB = endpoint("edge-b", EndpointRouteClass.Direct, title = "Finland", server = "edge-b.example", routeId = "reality", routePriority = 100)
        val edgeBRu = endpoint("edge-b-ru", EndpointRouteClass.Direct, title = "Finland", server = "edge-b.example", routeId = "reality-ru", routePriority = 100)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(edgeA, edgeB, edgeARu, edgeBRu),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )

        assertEquals(listOf(edgeBRu.id, edgeARu.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun twoPhysicalEdgesKeepTheRussianRelayAndReserveInsideAWidenedWindow() {
        val edgeA = endpoint("edge-a-ru", EndpointRouteClass.Direct, title = "Finland", server = "edge-a.example", routeId = "reality-ru", routePriority = 90)
        val edgeB = endpoint("edge-b-ru", EndpointRouteClass.Direct, title = "Finland", server = "edge-b.example", routeId = "reality-ru", routePriority = 100)
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example", routePriority = 50)
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "cdn.example",
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(edgeA, edgeB, relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = foreignNetwork,
        )

        assertEquals(4, ranked.size)
        assertEquals(listOf(edgeB.id, edgeA.id, reserve.id, relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun russianNetworksLeadWithTheRuDecoyAndForeignNetworksWithThePrimaryDecoy() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val directRu = endpoint("direct-ru", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")

        val russian = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=ru",
        )
        val foreign = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, directRu),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:test;cc=de",
        )

        assertEquals(directRu.id, russian.first().endpoint.id)
        assertEquals(direct.id, foreign.first().endpoint.id)
    }

    @Test
    fun explicitEntryCountryDeprioritizesTheRelayOnForeignNetworks() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", entryCountry = "ru")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(relay, reserve),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:hotel;cc=de",
        )

        assertEquals(listOf(reserve.id, relay.id), ranked.map { it.endpoint.id },
            "a russian-entry relay is a non-local detour for a german network")
    }

    @Test
    fun explicitEntryCountryKeepsTheRelayLocalOnMatchingNetworks() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", entryCountry = "ru")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(reserve, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:home;cc=ru",
        )

        assertEquals(listOf(relay.id), ranked.map { it.endpoint.id })
    }

    @Test
    fun explicitEntryCountryFallsBackToFrontingOnUnknownCountryNetworks() {
        val relay = endpoint("msk", EndpointRouteClass.MskRelay, title = "Finland", entryCountry = "ru")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(reserve, relay),
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = "wifi:unlabeled",
        )

        assertEquals(listOf(relay.id), ranked.map { it.endpoint.id },
            "an unreported network country keeps the russian-fronting assumption")
    }

    @Test
    fun relayDecoysCollapseAndBothPhysicalRelaysKeepWindowSeats() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland")
        val relayA = relayVariants("a", "relay-a.example", 4)
        val relayB = relayVariants("b", "relay-b.example", 4)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = relayB + direct + relayA,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = "installation-collapse",
        )
        val relayEndpoints = ranked.filter { it.endpoint.routeClass == EndpointRouteClass.MskRelay }

        assertEquals(3, ranked.size)
        assertEquals(2, relayEndpoints.size)
        assertEquals(setOf("relay-a.example", "relay-b.example"), relayEndpoints.map { it.endpoint.server }.toSet())
    }

    private fun relayVariants(groupTag: String, server: String, count: Int, routePriority: Int? = null): List<Endpoint> =
        (1..count).map { index ->
            endpoint(
                "$groupTag-v$index",
                EndpointRouteClass.MskRelay,
                title = "Finland",
                server = server,
                routePriority = routePriority,
            )
        }

    private fun firstRelayGroupServer(endpoints: List<Endpoint>, salt: String): String =
        EndpointSelectionPolicy.rank(
            endpoints = endpoints,
            records = emptyList(),
            preferredEndpointId = null,
            networkKey = network,
            tiebreakSalt = salt,
        ).first().endpoint.server

    @Test
    fun relayGroupPreferenceIsInvariantToTheDecoyVariantCount() {
        val serverA = "relay-a.example"
        val serverB = "relay-b.example"
        val salt = "installation-invariance"

        val fewA = relayVariants("a", serverA, 1) + relayVariants("b", serverB, 4)
        val manyA = relayVariants("a", serverA, 4) + relayVariants("b", serverB, 1)

        assertEquals(firstRelayGroupServer(fewA, salt), firstRelayGroupServer(manyA, salt),
            "the preferred physical relay must not depend on how many SNI variants each box publishes")
    }

    @Test
    fun relayGroupPreferenceSpreadsTheFleetAcrossPhysicalRelays() {
        val endpoints = relayVariants("a", "relay-a.example", 4) + relayVariants("b", "relay-b.example", 4)
        val leaders = (1..40).map { index ->
            firstRelayGroupServer(endpoints, "installation-$index")
        }.toSet()
        assertEquals(setOf("relay-a.example", "relay-b.example"), leaders,
            "equal-capacity relays must both receive fleet share, not just one hash winner")
    }

    @Test
    fun demotedRelayGroupIsNeverPreferredOverAHealthyOne() {
        val endpoints = relayVariants("a", "relay-a.example", 4, routePriority = 50) +
            relayVariants("b", "relay-b.example", 4, routePriority = 100)
        (1..10).forEach { index ->
            assertEquals("relay-b.example", firstRelayGroupServer(endpoints, "installation-$index"),
                "the demoted relay must lose before the rendezvous group stage runs")
        }
    }

    @Test
    fun relayGroupPreferenceIsStableForTheSameInstallation() {
        val endpoints = relayVariants("a", "relay-a.example", 4) + relayVariants("b", "relay-b.example", 4)
        val first = firstRelayGroupServer(endpoints.shuffled(), "installation-stable")
        val second = firstRelayGroupServer(endpoints.shuffled(), "installation-stable")
        assertEquals(first, second)
    }


    private fun pingRecord(endpointId: String, rttMs: Long, atEpochSeconds: Long = 900L) = EndpointHealthRecord(
        endpointId = endpointId,
        networkKey = network,
        pingSamples = listOf(EndpointPingSample(atEpochSeconds = atEpochSeconds, rttMs = rttMs)),
    )

    private fun firstRelayGroupServerWithPing(
        endpoints: List<Endpoint>,
        records: List<EndpointHealthRecord>,
        salt: String,
    ): String = EndpointSelectionPolicy.rank(
        endpoints = endpoints,
        records = records,
        preferredEndpointId = null,
        networkKey = network,
        tiebreakSalt = salt,
        nowEpochSeconds = 1_000L,
    ).first().endpoint.server

    @Test
    fun farRelayGroupIsExcludedFromThePingPool() {
        val near = relayVariants("near", "relay-near.example", 4)
        val far = relayVariants("far", "relay-far.example", 4)
        val records = listOf(pingRecord(near.first().id, 10L)) + far.map { pingRecord(it.id, 80L) }
        (1..10).forEach { index ->
            assertEquals(
                "relay-near.example",
                firstRelayGroupServerWithPing(near + far, records, "installation-$index"),
                "a relay 70ms beyond the margin must leave the rendezvous pool entirely",
            )
        }
    }

    @Test
    fun nearRelayGroupsBothStayInThePingPool() {
        val a = relayVariants("a", "relay-a.example", 4)
        val b = relayVariants("b", "relay-b.example", 4)
        // best 10ms -> margin max(20ms, 30%) = 20ms -> pool threshold 30ms, b at 25ms stays in.
        val records = listOf(pingRecord(a.first().id, 10L), pingRecord(b.first().id, 25L))
        val leaders = (1..40).map { index ->
            firstRelayGroupServerWithPing(a + b, records, "installation-$index")
        }.toSet()
        assertEquals(setOf("relay-a.example", "relay-b.example"), leaders,
            "relays inside the margin remain interchangeable and keep the fleet spread")
    }

    @Test
    fun relayGroupWithoutPingEvidenceStaysEligible() {
        val measured = relayVariants("m", "relay-measured.example", 4)
        val unknown = relayVariants("u", "relay-unknown.example", 4)
        val records = listOf(pingRecord(measured.first().id, 10L))
        val leaders = (1..40).map { index ->
            firstRelayGroupServerWithPing(measured + unknown, records, "installation-$index")
        }.toSet()
        assertEquals(setOf("relay-measured.example", "relay-unknown.example"), leaders,
            "missing measurements must fail open, not shrink the failover inventory")
    }

    @Test
    fun stalePingEvidenceIsIgnored() {
        val near = relayVariants("near", "relay-near.example", 4)
        val far = relayVariants("far", "relay-far.example", 4)
        val stale = 1_000L - 25L * 60L * 60L
        val records = listOf(pingRecord(near.first().id, 10L, atEpochSeconds = stale)) +
            far.map { pingRecord(it.id, 80L, atEpochSeconds = stale) }
        val leaders = (1..40).map { index ->
            firstRelayGroupServerWithPing(near + far, records, "installation-$index")
        }.toSet()
        assertEquals(setOf("relay-near.example", "relay-far.example"), leaders,
            "evidence older than the ttl must not gate the pool")
    }

    @Test
    fun throughputDemotedPingPreferredGroupStillLoses() {
        val demoted = relayVariants("d", "relay-demoted.example", 4)
        val healthy = relayVariants("h", "relay-healthy.example", 4)
        val records = healthy.map { pingRecord(it.id, 12L) } +
            demoted.map { endpoint ->
                throughputRecord(endpoint.id, network, demotedAt = 900L)
                    .copy(pingSamples = listOf(EndpointPingSample(atEpochSeconds = 900L, rttMs = 8L)))
            }
        (1..10).forEach { index ->
            val ranked = EndpointSelectionPolicy.rank(
                endpoints = demoted + healthy,
                records = records,
                preferredEndpointId = null,
                networkKey = network,
                tiebreakSalt = "installation-$index",
                nowEpochSeconds = 1_000L,
            )
            assertEquals("relay-healthy.example", ranked.first().endpoint.server,
                "quality evidence dominates locality: the demoted group loses even when nearest")
        }
    }

    @Test
    fun tunnelQualityFailureDemotesTheDegradedRoute() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        health.recordPassiveFailure(direct.id, network, ConnectFailureClass.TunnelQuality)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            currentEndpointId = direct.id,
            nowEpochSeconds = health.currentEpochSeconds(),
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
        assertTrue(
            ranked.first { it.endpoint.id == direct.id }.reasons.any { it.startsWith("quality:") },
            "the degradation evidence must be visible as an explicit quality penalty",
        )
    }

    @Test
    fun tunnelQualityPenaltySurvivesRoutinePassiveSuccessEviction() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        health.recordPassiveFailure(direct.id, network, ConnectFailureClass.TunnelQuality)
        repeat(20) {
            now += 60
            health.recordPassiveSuccess(direct.id, network, latencyMs = 100)
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = now,
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
        assertTrue(
            ranked.first { it.endpoint.id == direct.id }.reasons.any { it.startsWith("quality:") },
            "ordinary passive successes must not evict the six-hour anti-reselection memory",
        )
    }

    @Test
    fun tunnelQualityPenaltySharesTheSameOuterTransportPathAcrossDirectDecoys() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val measured = endpoint("direct-a", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val sibling = endpoint("direct-b", EndpointRouteClass.Direct, title = "Finland")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        health.recordPassiveFailure(measured.id, network, ConnectFailureClass.TunnelQuality)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(measured, sibling, relay),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = health.currentEpochSeconds(),
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
        val direct = ranked.first { it.endpoint.routeClass == EndpointRouteClass.Direct }
        assertEquals(sibling.id, direct.endpoint.id)
        assertTrue(
            direct.reasons.any { it.startsWith("quality:") },
            "a decoy of the same outer path must not evade the degradation penalty",
        )
    }

    @Test
    fun tunnelQualityPenaltyExpiryDoesNotLeaveAGenericVerificationPenalty() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val failedAt = 1_000L
        val records = listOf(
            EndpointHealthRecord(
                endpointId = direct.id,
                networkKey = network,
                events = listOf(
                    EndpointHealthEvent(
                        atEpochSeconds = failedAt,
                        kind = HealthEventKind.PassiveVerification,
                        success = false,
                        failureClass = ConnectFailureClass.TunnelQuality,
                    ),
                ),
            ),
        )

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = failedAt + TunnelQualityPolicy.SelectionEvidenceTtlSeconds + 1,
        )

        assertEquals(direct.id, ranked.first().endpoint.id)
    }

    @Test
    fun earlyTunnelDeathCountsAsConnectLevelEvidence() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })

        health.recordConnectSuccess("endpoint", network, latencyMs = 200)
        now++
        health.recordConnectFailure("endpoint", network, ConnectFailureClass.EarlyTunnelDeath)

        val record = health.recordFor("endpoint", network)
        val (attempts, rate) = record!!.connectFailureRate(10)
        assertEquals(2, attempts)
        assertEquals(0.5, rate, 0.0001)
    }

    @Test
    fun singleEarlyDeathDemotesThePathWithoutEscalatingToReserve() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "reserve.example",
        )
        health.recordConnectSuccess(direct.id, network, latencyMs = 200)
        now++
        health.recordConnectFailure(direct.id, network, ConnectFailureClass.EarlyTunnelDeath)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay, reserve),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = health.currentEpochSeconds(),
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
        assertTrue(
            ranked.none { it.reasons.any { reason -> reason.startsWith("early-death-escalation:") } },
            "one early death is evidence against that path, never against the whole class",
        )
    }

    @Test
    fun earlyDeathsOnDistinctPrimaryPathsEscalateTheReserve() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "reserve.example",
        )
        health.recordConnectFailure(direct.id, foreignNetwork, ConnectFailureClass.EarlyTunnelDeath)
        now++
        health.recordConnectFailure(relay.id, foreignNetwork, ConnectFailureClass.EarlyTunnelDeath)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay, reserve),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = foreignNetwork,
            nowEpochSeconds = health.currentEpochSeconds(),
        )

        assertEquals(reserve.id, ranked.first().endpoint.id)
        assertTrue(
            ranked.first { it.endpoint.id == relay.id }.reasons.any { it.startsWith("early-death-escalation:") },
        )
        assertTrue(
            ranked.first { it.endpoint.id == direct.id }.reasons.any { it.startsWith("early-death-escalation:") },
        )
    }

    @Test
    fun earlyDeathsOnDecoysOfOnePhysicalPathDoNotEscalate() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val decoyA = endpoint("direct-a", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val decoyB = endpoint("direct-b", EndpointRouteClass.Direct, title = "Finland", routeId = "reality")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "reserve.example",
        )
        health.recordConnectFailure(decoyA.id, network, ConnectFailureClass.EarlyTunnelDeath)
        now++
        health.recordConnectFailure(decoyB.id, network, ConnectFailureClass.EarlyTunnelDeath)

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(decoyA, decoyB, relay, reserve),
            records = health.all(),
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = health.currentEpochSeconds(),
        )

        assertEquals(relay.id, ranked.first().endpoint.id)
    }

    @Test
    fun staleEarlyDeathMarksDoNotEscalate() {
        val direct = endpoint("direct", EndpointRouteClass.Direct, title = "Finland", routeId = "reality-ru")
        val relay = endpoint("relay", EndpointRouteClass.MskRelay, title = "Finland", server = "relay.example")
        val reserve = endpoint(
            "reserve",
            EndpointRouteClass.XhttpFallback,
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "reserve.example",
        )
        val markedAt = 1_000L
        val records = listOf(direct, relay).map { marked ->
            EndpointHealthRecord(
                endpointId = marked.id,
                networkKey = network,
                events = listOf(
                    EndpointHealthEvent(
                        atEpochSeconds = markedAt,
                        kind = HealthEventKind.ConnectAttempt,
                        success = false,
                        failureClass = ConnectFailureClass.EarlyTunnelDeath,
                    ),
                ),
            )
        }

        val ranked = EndpointSelectionPolicy.rank(
            endpoints = listOf(direct, relay, reserve),
            records = records,
            preferredEndpointId = null,
            networkKey = network,
            nowEpochSeconds = markedAt + EarlyTunnelDeathPolicy.EscalationEvidenceWindowSeconds + 1,
        )

        assertTrue(
            ranked.none { it.reasons.any { reason -> reason.startsWith("early-death-escalation:") } },
            "aged-out marks stay ordinary per-path evidence but must stop escalating the class",
        )
    }

    private fun throughputRecord(endpointId: String, networkKey: String, demotedAt: Long) = EndpointHealthRecord(
        endpointId = endpointId,
        networkKey = networkKey,
        throughputState = EndpointThroughputState(
            consecutivePoor = 3,
            demoted = true,
            demotedAtEpochSeconds = demotedAt,
        ),
    )

    private fun endpoint(
        id: String,
        routeClass: EndpointRouteClass,
        title: String,
        protocol: TransportProtocol = TransportProtocol.VlessReality,
        server: String = "vpn.example",
        port: Int = 443,
        routeId: String? = null,
        routePriority: Int? = null,
        entryCountry: String? = null,
        transport: String = if (protocol == TransportProtocol.VlessXhttp) "xhttp" else "tcp",
        security: String = if (protocol == TransportProtocol.VlessXhttp) "tls" else "reality",
    ) = Endpoint(
        id = id,
        title = title,
        protocol = protocol,
        server = server,
        port = port,
        uuid = "11111111-2222-3333-4444-555555555555",
        security = security,
        transport = transport,
        routeClass = routeClass,
        routeId = routeId,
        routePriority = routePriority,
        entryCountry = entryCountry,
    )
}
