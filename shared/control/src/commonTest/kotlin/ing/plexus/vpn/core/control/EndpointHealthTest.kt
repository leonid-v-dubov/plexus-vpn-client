package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EndpointHealthTest {
    @Test
    fun codecRoundTripsRecordWithoutEndpointSecrets() {
        val record = EndpointHealthRecord(
            endpointId = "vless-hash",
            networkKey = "wifi:hash",
            events = listOf(
                EndpointHealthEvent(
                    atEpochSeconds = 10,
                    kind = HealthEventKind.ConnectAttempt,
                    success = false,
                    failureClass = ConnectFailureClass.ConnectTimeout,
                ),
            ),
            lastFailureAtEpochSeconds = 10,
            lastFailureClass = ConnectFailureClass.ConnectTimeout,
        )

        val decoded = EndpointHealthCodec.decode(EndpointHealthCodec.encode(record))

        assertNotNull(decoded)
        assertEquals(record, decoded)
        assertEquals(false, EndpointHealthCodec.encode(record).contains("vpn.example"))
    }

    @Test
    fun connectRateUsesOnlyConnectAttemptsNotPassiveVerification() {
        val record = EndpointHealthRecord(
            endpointId = "endpoint",
            networkKey = "wifi:test",
            events = listOf(
                EndpointHealthEvent(1, HealthEventKind.ConnectAttempt, true),
                EndpointHealthEvent(2, HealthEventKind.ConnectAttempt, false, ConnectFailureClass.ConnectTimeout),
                EndpointHealthEvent(3, HealthEventKind.PassiveVerification, true),
                EndpointHealthEvent(4, HealthEventKind.PassiveVerification, true),
            ),
        )

        val (attempts, rate) = record.connectFailureRate(10)

        assertEquals(2, attempts)
        assertEquals(0.5, rate, 0.0001)
    }

    @Test
    fun passiveProbesDoNotEvictConnectAttemptMemory() {
        val record = EndpointHealthRecord(
            endpointId = "endpoint",
            networkKey = "wifi:test",
            events = listOf(
                EndpointHealthEvent(1, HealthEventKind.ConnectAttempt, false, ConnectFailureClass.ConnectTimeout),
            ),
        )
        var updated = record
        repeat(20) { index ->
            updated = updated.withEvent(
                EndpointHealthEvent(10L + index, HealthEventKind.PassiveVerification, true),
                windowSize = 20,
            )
        }

        assertEquals(1, updated.connectAttempts(10).size)
        assertEquals(21, updated.events.size)
    }

    @Test
    fun repositoryCapsTheAppendWindow() {
        val store = MemoryHealthStore()
        var now = 0L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now }, windowSize = 5)
        repeat(7) {
            health.recordConnectFailure("endpoint", "wifi:test", ConnectFailureClass.ConnectTimeout)
            now++
        }

        val record = health.recordFor("endpoint", "wifi:test")
        assertEquals(5, record?.events?.size)
        assertEquals(2L, record?.events?.first()?.atEpochSeconds)
        assertEquals(7, store.appendedEvents.size)
    }
    @Test
    fun newestPingRttMsByEndpointSeedsDisplayPerNetwork() {
        val store = MemoryHealthStore()
        var now = 100L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now })

        health.recordPingSample("endpoint-a", "wifi:home", 31)
        now += 30
        health.recordPingSample("endpoint-a", "wifi:home", 27)
        health.recordPingSample("endpoint-b", "wifi:home", 55)
        health.recordPingSample("endpoint-c", "cellular:ru", 90)

        val seeded = health.newestPingRttMsByEndpoint("wifi:home")

        assertEquals(mapOf("endpoint-a" to 27L, "endpoint-b" to 55L), seeded)
        assertTrue(health.newestPingRttMsByEndpoint("wifi:other").isEmpty())
        assertEquals(mapOf("endpoint-c" to 90L), health.newestPingRttMsByEndpoint("cellular:ru"))
    }

    @Test
    fun newestPingRttMsByEndpointSurvivesJournalReplay() {
        val store = MemoryHealthStore()
        var now = 100L
        val writer = EndpointHealthRepository(store, nowEpochSeconds = { now })
        writer.recordPingSample("endpoint-a", "wifi:home", 31)
        now += 30
        writer.recordPingSample("endpoint-a", "wifi:home", 27)

        // A fresh repository over the same journal replays what the process
        // restart would see: the seeded display value must survive death.
        val restarted = EndpointHealthRepository(store, nowEpochSeconds = { now })

        assertEquals(mapOf("endpoint-a" to 27L), restarted.newestPingRttMsByEndpoint("wifi:home"))
    }

    @Test
    fun localRoutingAbsenceIsNotEndpointEvidence() {
        val store = MemoryHealthStore()
        var now = 0L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now }, windowSize = 5)

        health.recordConnectFailure("endpoint", "wifi:test", ConnectFailureClass.NetworkUnreachable)
        now++
        health.recordPassiveFailure("endpoint", "wifi:test", ConnectFailureClass.NetworkUnreachable)

        assertNull(health.recordFor("endpoint", "wifi:test"))
        assertTrue(store.appendedEvents.isEmpty())

        health.recordConnectFailure("endpoint", "wifi:test", ConnectFailureClass.ConnectTimeout)
        assertEquals(1, health.recordFor("endpoint", "wifi:test")?.events?.size)
        assertEquals(1, store.appendedEvents.size)
    }

    @Test
    fun replayFoldsEventLinesIntoSnapshotState() {
        val snapshot = EndpointHealthRecord(
            endpointId = "endpoint",
            networkKey = "wifi:test",
            events = listOf(EndpointHealthEvent(1, HealthEventKind.ConnectAttempt, true)),
            lastSuccessAtEpochSeconds = 1,
        )
        val eventLines = (2..5).map { at ->
            EndpointHealthCodec.encodeEvent(
                EndpointHealthEventLine(
                    "endpoint",
                    "wifi:test",
                    EndpointHealthEvent(at.toLong(), HealthEventKind.PassiveVerification, true, latencyMs = 100),
                ),
            )
        }
        val journal = sequenceOf(EndpointHealthCodec.encode(snapshot)) + eventLines.asSequence()

        val replayed = EndpointHealthJournal.replay(journal, windowSize = 20)

        val record = replayed.single()
        assertEquals(5, record.events.size)
        assertEquals(5L, record.lastSuccessAtEpochSeconds)
        assertEquals(100L, record.lastLatencyMs)
    }

    @Test
    fun eventEnvelopeNeverDecodesAsEmptySnapshot() {
        val envelope = EndpointHealthCodec.encodeEvent(
            EndpointHealthEventLine(
                "endpoint",
                "wifi:test",
                EndpointHealthEvent(7, HealthEventKind.PassiveVerification, false, ConnectFailureClass.TunnelVerification),
            ),
        )

        val decoded = EndpointHealthCodec.decodeLine(envelope)

        assert(decoded is EndpointHealthJournalLine.Event) { "envelope decoded as $decoded" }
    }

    @Test
    fun replayToleratesCorruptLinesAndAppliesWindow() {
        val events = (1..30).map { at ->
            EndpointHealthCodec.encodeEvent(
                EndpointHealthEventLine(
                    "endpoint",
                    "wifi:test",
                    EndpointHealthEvent(at.toLong(), HealthEventKind.PassiveVerification, true),
                ),
            )
        }
        val journal = events.asSequence() + sequenceOf("not json at all", "{\"broken\":")

        val replayed = EndpointHealthJournal.replay(journal, windowSize = 20)

        val record = replayed.single()
        assertEquals(20, record.events.size)
        assertEquals(30L, record.events.last().atEpochSeconds)
    }

    @Test
    fun qualityDegradationStaysActiveUntilItsTtl() {
        val record = EndpointHealthRecord(
            endpointId = "endpoint",
            networkKey = "wifi:test",
            events = listOf(
                EndpointHealthEvent(
                    atEpochSeconds = 1_000,
                    kind = HealthEventKind.PassiveVerification,
                    success = false,
                    failureClass = ConnectFailureClass.TunnelQuality,
                ),
            ),
        )

        assertTrue(record.qualityDegradationActive(nowEpochSeconds = 1_000 + 6L * 60L * 60L))
        assertFalse(record.qualityDegradationActive(nowEpochSeconds = 1_000 + 6L * 60L * 60L + 1L))
    }

    @Test
    fun laterBinarySuccessDoesNotClearQualityDegradation() {
        val record = EndpointHealthRecord(
            endpointId = "endpoint",
            networkKey = "wifi:test",
            events = listOf(
                EndpointHealthEvent(
                    atEpochSeconds = 1_000,
                    kind = HealthEventKind.PassiveVerification,
                    success = false,
                    failureClass = ConnectFailureClass.TunnelQuality,
                ),
                EndpointHealthEvent(
                    atEpochSeconds = 1_100,
                    kind = HealthEventKind.PassiveVerification,
                    success = true,
                ),
            ),
        )

        assertTrue(record.qualityDegradationActive(nowEpochSeconds = 1_200))
    }

    @Test
    fun qualityDegradationSurvivesPassiveEvidenceWindowEviction() {
        val store = MemoryHealthStore(windowSize = 2)
        var now = 1_000L
        val health = EndpointHealthRepository(store, nowEpochSeconds = { now }, windowSize = 2)
        health.recordPassiveFailure("endpoint", "wifi:test", ConnectFailureClass.TunnelQuality)
        repeat(2) {
            now++
            health.recordPassiveSuccess("endpoint", "wifi:test", latencyMs = 100)
        }

        val current = health.recordFor("endpoint", "wifi:test")
        val replayed = store.load().single()

        assertNotNull(current)
        assertTrue(current.events.none { it.failureClass == ConnectFailureClass.TunnelQuality })
        assertTrue(current.qualityDegradationActive(nowEpochSeconds = now))
        assertTrue(replayed.qualityDegradationActive(nowEpochSeconds = now))
        val compactedSnapshot = EndpointHealthCodec.decode(EndpointHealthCodec.encode(replayed))
        assertNotNull(compactedSnapshot)
        assertTrue(compactedSnapshot.qualityDegradationActive(nowEpochSeconds = now))
    }
}

class MemoryHealthStore(
    private val windowSize: Int = EndpointHealthRepository.DefaultWindowSize,
    private val throughputConfig: ThroughputEvidenceConfig = ThroughputEvidenceConfig(),
) : EndpointHealthStore {
    val appendedEvents = mutableListOf<EndpointHealthEvent>()
    val appendedThroughputEvents = mutableListOf<EndpointThroughputEventLine>()
    private val journalLines = mutableListOf<String>()

    override fun load(): List<EndpointHealthRecord> =
        EndpointHealthJournal.replay(journalLines.asSequence(), windowSize, throughputConfig)

    override fun appendEvent(endpointId: String, networkKey: String, event: EndpointHealthEvent) {
        appendedEvents += event
        journalLines += EndpointHealthCodec.encodeEvent(EndpointHealthEventLine(endpointId, networkKey, event))
    }

    override fun appendThroughputEvent(line: EndpointThroughputEventLine) {
        appendedThroughputEvents += line
        journalLines += EndpointHealthCodec.encodeThroughputEvent(line)
    }

    override fun appendPingEvent(line: EndpointPingEventLine) {
        journalLines += EndpointHealthCodec.encodePingEvent(line)
    }
}
