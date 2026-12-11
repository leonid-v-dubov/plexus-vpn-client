package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DirectReachabilityEvidenceTest {
    private val network = "wifi:test"

    @Test
    fun `three consecutive failures suppress bypass`() {
        var record = DirectReachabilityRecord(network)
        repeat(2) {
            record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 100L + it)
            assertFalse(DirectReachabilityEvidence.suppressed(record, 100L + it))
        }
        record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 200L)
        assertTrue(DirectReachabilityEvidence.suppressed(record, 200L))
        assertEquals(200L, record.suppressedSinceEpochSeconds)
    }

    @Test
    fun `a success breaks the failure streak`() {
        var record = DirectReachabilityRecord(network)
        record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 1L)
        record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 2L)
        record = DirectReachabilityEvidence.next(record, reachable = true, nowEpochSeconds = 3L)
        record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 4L)
        assertFalse(DirectReachabilityEvidence.suppressed(record, 4L))
        assertEquals(1, record.consecutiveFailures)
    }

    @Test
    fun `three consecutive successes restore bypass`() {
        var record = DirectReachabilityRecord(network)
        repeat(3) {
            record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 10L + it)
        }
        assertTrue(DirectReachabilityEvidence.suppressed(record, 20L))
        record = DirectReachabilityEvidence.next(record, reachable = true, nowEpochSeconds = 21L)
        record = DirectReachabilityEvidence.next(record, reachable = true, nowEpochSeconds = 22L)
        assertTrue(DirectReachabilityEvidence.suppressed(record, 22L))
        record = DirectReachabilityEvidence.next(record, reachable = true, nowEpochSeconds = 23L)
        assertFalse(DirectReachabilityEvidence.suppressed(record, 23L))
        assertEquals(null, record.suppressedSinceEpochSeconds)
    }

    @Test
    fun `suppression decays after the ttl`() {
        var record = DirectReachabilityRecord(network)
        repeat(3) {
            record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = 100L + it)
        }
        val suppressedAt = record.suppressedSinceEpochSeconds!!
        val beforeExpiry = suppressedAt + DirectReachabilityEvidence.SuppressionTtlEpochSeconds - 1
        assertTrue(DirectReachabilityEvidence.suppressed(record, beforeExpiry))
        val afterExpiry = suppressedAt + DirectReachabilityEvidence.SuppressionTtlEpochSeconds
        assertFalse(DirectReachabilityEvidence.suppressed(record, afterExpiry))
        // A lapsed suppression re-enters evaluation as a fresh slate: one new
        // failure does not immediately re-suppress.
        record = DirectReachabilityEvidence.next(record, reachable = false, nowEpochSeconds = afterExpiry)
        assertFalse(DirectReachabilityEvidence.suppressed(record, afterExpiry))
        assertEquals(1, record.consecutiveFailures)
    }

    @Test
    fun `repository persists outcomes and reports the suppressed flag`() {
        val store = FakeStore()
        var now = 1_000L
        val repository = DirectReachabilityRepository(store) { now }
        assertFalse(repository.bypassSuppressed(network))
        assertFalse(repository.recordProbeOutcome(network, reachable = false))
        assertFalse(repository.recordProbeOutcome(network, reachable = false))
        assertTrue(repository.recordProbeOutcome(network, reachable = false))
        assertTrue(repository.bypassSuppressed(network))
        assertTrue(store.persisted.getValue(network).suppressedSinceEpochSeconds != null)
    }

    @Test
    fun `repository rolls back when the store fails`() {
        val store = FakeStore().apply { failOnPersist = true }
        val repository = DirectReachabilityRepository(store) { 500L }
        assertFalse(repository.recordProbeOutcome(network, reachable = false))
        assertFalse(repository.bypassSuppressed(network))
        assertEquals(null, store.persisted[network])
    }

    private class FakeStore : DirectReachabilityStore {
        var persisted: Map<String, DirectReachabilityRecord> = emptyMap()
        var failOnPersist = false

        override fun load(): Map<String, DirectReachabilityRecord> = persisted
        override fun persist(records: Map<String, DirectReachabilityRecord>) {
            if (failOnPersist) throw IllegalStateException("store broken")
            persisted = records
        }
    }
}
