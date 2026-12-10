package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EndpointThroughputTest {
    private val network = "wifi:hash;cc=ru"
    private val config = ThroughputEvidenceConfig()

    @Test
    fun passiveWindowRequiresSustainedBytes() {
        val counter = PassiveThroughputWindowCounter(windowMs = 1_000L, minimumWindowBytes = 1_000L)

        assertNull(counter.observe(0L, 0L))
        assertNull(counter.observe(500L, 500L))
        assertNull(counter.observe(999L, 1_000L), "below-floor windows are not evidence")
        val completed = counter.observe(1_999L, 2_000L)

        assertNotNull(completed)
        assertEquals(1_000L, completed.bytes)
        assertEquals(1_000L, completed.durationMs)
        assertEquals(0.008, completed.megabitsPerSecond, 0.0001)
    }

    @Test
    fun passiveWindowResetDropsPartialAttribution() {
        val counter = PassiveThroughputWindowCounter(windowMs = 1_000L, minimumWindowBytes = 1_000L)

        assertNull(counter.observe(0L, 0L))
        assertNull(counter.observe(900L, 500L))
        counter.reset()
        assertNull(counter.observe(1_900L, 600L), "reset starts a new window instead of inheriting bytes")
        assertNull(counter.observe(1_900L, 1_600L), "the post-reset window has no new sustained bytes")
    }

    @Test
    fun uniformSlowNetworkThroughputIsNotPoor() {
        val reference = sample(at = 100, mbps = 3.0)
        val measured = sample(at = 101, mbps = 2.9)

        val verdict = ThroughputEvidenceEvaluator.verdictFor(measured, reference.megabitsPerSecond, config)

        assertEquals(ThroughputSampleVerdict.Good, verdict)
    }

    @Test
    fun muchSlowerThanSiblingIsPoor() {
        val measured = sample(at = 101, mbps = 3.0)

        val verdict = ThroughputEvidenceEvaluator.verdictFor(measured, 30.0, config)

        assertEquals(ThroughputSampleVerdict.Poor, verdict)
    }

    @Test
    fun threeConsecutivePoorSamplesDemoteOnlyAfterTheThird() {
        var now = 1_000L
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now)

        recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        assertFalse(health.recordFor("slow", network)?.throughputState?.demoted == true)
        recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        assertFalse(health.recordFor("slow", network)?.throughputState?.demoted == true)
        recordThroughput(health, "slow", 3.0, now, setOf("slow", "fast"))

        val state = health.recordFor("slow", network)?.throughputState
        assertNotNull(state)
        assertTrue(state.demoted)
        assertEquals(3, state.consecutivePoor)
    }

    @Test
    fun inconclusiveEvidenceBreaksTheConsecutivePoorRun() {
        var now = 1_000L
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now)

        recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        recordThroughput(health, "slow", 18.0, now++, setOf("slow", "fast"))
        assertEquals(0, health.recordFor("slow", network)?.throughputState?.consecutivePoor)
        recordThroughput(health, "slow", 3.0, now, setOf("slow", "fast"))

        assertFalse(health.recordFor("slow", network)?.throughputState?.demoted == true)
        assertEquals(1, health.recordFor("slow", network)?.throughputState?.consecutivePoor)
    }

    @Test
    fun threeGoodSamplesRestoreADemotedCandidate() {
        var now = 1_000L
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now)
        repeat(3) {
            recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        }
        assertTrue(health.recordFor("slow", network)?.throughputState?.demoted == true)

        recordThroughput(health, "slow", 27.0, now++, setOf("slow", "fast"))
        recordThroughput(health, "slow", 27.0, now++, setOf("slow", "fast"))
        assertTrue(health.recordFor("slow", network)?.throughputState?.demoted == true)
        recordThroughput(health, "slow", 27.0, now, setOf("slow", "fast"))

        val state = health.recordFor("slow", network)?.throughputState
        assertNotNull(state)
        assertFalse(state.demoted)
        assertEquals(0, state.consecutivePoor)
        assertEquals(0, state.consecutiveGood)
    }

    @Test
    fun expiryRestoresADemotedCandidateWithoutNewEvidence() {
        var now = 1_000L
        val health = EndpointHealthRepository(MemoryHealthStore(), nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now)
        repeat(3) {
            recordThroughput(health, "slow", 3.0, now++, setOf("slow", "fast"))
        }
        val demoted = health.recordFor("slow", network)?.throughputState
        assertNotNull(demoted)
        assertTrue(demoted.demoted)

        now += config.evidenceTtlSeconds + 1
        val effective = ThroughputEvidenceEvaluator.effectiveState(demoted, now, config)

        assertFalse(effective.demoted)
        assertEquals(0, effective.consecutivePoor)
    }

    @Test
    fun expiredSiblingEvidenceDoesNotFeedTheRelativeReference() {
        var now = 1_000L
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now)

        now += config.evidenceTtlSeconds + 1
        recordThroughput(health, "slow", 3.0, now, setOf("slow", "fast"))

        assertEquals(ThroughputSampleVerdict.Inconclusive, store.appendedThroughputEvents.last().verdict)
        assertFalse(health.recordFor("slow", network)?.throughputState?.demoted == true)
    }

    @Test
    fun throughputEvidenceDoesNotLeakAcrossNetworks() {
        var now = 1_000L
        val store = MemoryHealthStore()
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        seedSiblingReference(health, "fast", 30.0, now, network = "wifi:one;cc=ru")

        recordThroughput(
            health,
            "slow",
            3.0,
            now,
            setOf("slow", "fast"),
            network = "wifi:two;cc=ru",
        )

        assertEquals(ThroughputSampleVerdict.Inconclusive, store.appendedThroughputEvents.last().verdict)
    }

    @Test
    fun speedtestAttributionRequiresTheSameEndpointAndNetwork() {
        val start = ThroughputEvidenceAttribution.beginSpeedTest(
            activeEndpointId = "endpoint-a",
            networkKey = network,
            tunnelActive = true,
        )

        assertNotNull(start)
        assertEquals(
            start,
            ThroughputEvidenceAttribution.completeSpeedTest(start, "endpoint-a", network, tunnelActive = true),
        )
        assertNull(ThroughputEvidenceAttribution.completeSpeedTest(start, "endpoint-b", network, tunnelActive = true))
        assertNull(ThroughputEvidenceAttribution.completeSpeedTest(start, "endpoint-a", "wifi:other", tunnelActive = true))
        assertNull(ThroughputEvidenceAttribution.completeSpeedTest(start, "endpoint-a", network, tunnelActive = false))
    }

    @Test
    fun speedtestAttributionNeverStartsWithoutAnActiveTechnicalEndpoint() {
        assertNull(
            ThroughputEvidenceAttribution.beginSpeedTest(
                activeEndpointId = null,
                networkKey = network,
                tunnelActive = true,
            ),
        )
        assertNull(
            ThroughputEvidenceAttribution.beginSpeedTest(
                activeEndpointId = "endpoint-a",
                networkKey = network,
                tunnelActive = false,
            ),
        )
    }

    @Test
    fun siblingAttributionStaysInsideTheLogicalExit() {
        val first = endpoint("first", title = "Finland")
        val second = endpoint("second", title = "Finland")
        val otherExit = endpoint("other", title = "Moscow")

        val siblings = ThroughputEvidenceAttribution.siblingEndpointIds(
            listOf(first, second, otherExit),
            first.id,
        )

        assertEquals(setOf(first.id, second.id), siblings)
    }


    @Test
    fun baselineReferenceProducesPoorVerdictWithoutAnySibling() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val relay = endpoint("relay", title = "Finland")

        val record = health.recordThroughputSample(
            endpointId = relay.id,
            networkKey = network,
            bytes = (3.0 * 125_000.0).toLong(),
            durationMs = 1_000L,
            source = ThroughputSampleSource.PassiveTraffic,
            siblingEndpointIds = setOf(relay.id),
            baselineReferenceMbps = 80.0,
        )

        assertNotNull(record)
        assertEquals(1, record.throughputState.consecutivePoor,
            "3mbps against an 80mbps provider baseline is objective bottleneck evidence " +
                "even when no sibling was ever measured")
    }

    @Test
    fun missingSiblingAndBaselineStaysInconclusive() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val relay = endpoint("relay", title = "Finland")

        val record = health.recordThroughputSample(
            endpointId = relay.id,
            networkKey = network,
            bytes = (3.0 * 125_000.0).toLong(),
            durationMs = 1_000L,
            source = ThroughputSampleSource.PassiveTraffic,
            siblingEndpointIds = setOf(relay.id),
        )

        assertNotNull(record)
        assertEquals(0, record.throughputState.consecutivePoor,
            "without any reference the sample must not accuse the path")
    }

    @Test
    fun siblingReferenceWinsOverBaseline() {
        val store = MemoryHealthStore()
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })
        val sibling = endpoint("sibling", title = "Finland")
        val relay = endpoint("relay", title = "Finland")
        // sibling demonstrates 10mbps; the 80mbps baseline must not override it:
        // 6mbps is fine against the sibling but poor against the baseline.
        seedSiblingReference(health, sibling.id, 10.0, now)

        val record = health.recordThroughputSample(
            endpointId = relay.id,
            networkKey = network,
            bytes = (6.0 * 125_000.0).toLong(),
            durationMs = 1_000L,
            source = ThroughputSampleSource.PassiveTraffic,
            siblingEndpointIds = setOf(relay.id, sibling.id),
            baselineReferenceMbps = 80.0,
        )

        assertNotNull(record)
        assertEquals(0, record.throughputState.consecutivePoor,
            "same-exit sibling evidence is the cleaner comparison and must win")
    }

    private fun seedSiblingReference(
        health: EndpointHealthRepository,
        endpointId: String,
        mbps: Double,
        at: Long,
        network: String = this.network,
    ) {
        recordThroughput(health, endpointId, mbps, at, siblingEndpointIds = emptySet(), network = network)
    }

    private fun recordThroughput(
        health: EndpointHealthRepository,
        endpointId: String,
        mbps: Double,
        at: Long,
        siblingEndpointIds: Set<String>,
        network: String = this.network,
    ) {
        health.recordThroughputSample(
            endpointId = endpointId,
            networkKey = network,
            bytes = (mbps * 125_000.0).toLong(),
            durationMs = 1_000L,
            source = ThroughputSampleSource.ExplicitSpeedTest,
            siblingEndpointIds = siblingEndpointIds,
        )
    }

    private fun sample(at: Long, mbps: Double) = EndpointThroughputSample(
        atEpochSeconds = at,
        megabitsPerSecond = mbps,
        bytes = (mbps * 125_000.0).toLong(),
        durationMs = 1_000L,
        source = ThroughputSampleSource.ExplicitSpeedTest,
    )

    private fun endpoint(id: String, title: String) = Endpoint(
        id = id,
        title = title,
        protocol = TransportProtocol.VlessReality,
        routeClass = EndpointRouteClass.MskRelay,
    )
}
