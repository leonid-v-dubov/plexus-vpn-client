package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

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
        assertEquals(7, store.appended.size)
    }
}

class MemoryHealthStore : EndpointHealthStore {
    val appended = mutableListOf<EndpointHealthRecord>()

    override fun load(): List<EndpointHealthRecord> = emptyList()

    override fun append(record: EndpointHealthRecord) {
        appended += record
    }
}
