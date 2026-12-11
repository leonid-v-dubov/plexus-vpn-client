package ing.plexus.vpn.core.control

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Per-network evidence that direct (untunneled) RU reachability still works
 * while a vkturn session is active. Only the already hashed/coarse network key
 * and counters are stored — probe targets are compile-time constants and never
 * appear here. The whitelist-mode premise "direct RU connectivity always
 * works" can break; when the reference probes fail consecutively, bypass
 * routing is suppressed so compiled configs route everything through the
 * tunnel. */
@Serializable
data class DirectReachabilityRecord(
    val networkKey: String,
    val consecutiveFailures: Int = 0,
    val consecutiveSuccesses: Int = 0,
    val suppressedSinceEpochSeconds: Long? = null,
)

object DirectReachabilityEvidence {
    const val SuppressAfterConsecutiveFailures = 3
    const val RestoreAfterConsecutiveSuccesses = 3
    const val SuppressionTtlEpochSeconds = 3L * 24 * 60 * 60

    /** A suppression lapses after the TTL so a long-unused network re-enters
     * bypass evaluation instead of staying demoted forever. */
    fun suppressed(record: DirectReachabilityRecord?, nowEpochSeconds: Long): Boolean {
        val since = record?.suppressedSinceEpochSeconds ?: return false
        return nowEpochSeconds - since < SuppressionTtlEpochSeconds
    }

    /** Folds one probe-round outcome into the record. A lapsed suppression
     * resets to a fresh slate first so re-evaluation needs the full streak
     * again; restores clear the streak they consumed. */
    fun next(
        record: DirectReachabilityRecord,
        reachable: Boolean,
        nowEpochSeconds: Long,
    ): DirectReachabilityRecord {
        val base = if (
            record.suppressedSinceEpochSeconds != null && !suppressed(record, nowEpochSeconds)
        ) {
            record.copy(
                consecutiveFailures = 0,
                consecutiveSuccesses = 0,
                suppressedSinceEpochSeconds = null,
            )
        } else {
            record
        }
        return if (reachable) {
            val successes = base.consecutiveSuccesses + 1
            base.copy(
                consecutiveFailures = 0,
                consecutiveSuccesses =
                    if (successes >= RestoreAfterConsecutiveSuccesses) 0 else successes,
                suppressedSinceEpochSeconds =
                    if (successes >= RestoreAfterConsecutiveSuccesses) {
                        null
                    } else {
                        base.suppressedSinceEpochSeconds
                    },
            )
        } else {
            val failures = base.consecutiveFailures + 1
            base.copy(
                consecutiveSuccesses = 0,
                consecutiveFailures = failures,
                suppressedSinceEpochSeconds = base.suppressedSinceEpochSeconds
                    ?: failures.takeIf { it >= SuppressAfterConsecutiveFailures }
                        ?.let { nowEpochSeconds },
            )
        }
    }
}

/** Whole-map durable port for direct-reachability evidence. The data set is a
 * handful of coarse network keys, so implementations persist the full map
 * atomically rather than journaling; every mutation must be durable before
 * returning, same contract as [EndpointHealthStore]. */
interface DirectReachabilityStore {
    fun load(): Map<String, DirectReachabilityRecord>
    fun persist(records: Map<String, DirectReachabilityRecord>)
}

object DirectReachabilityCodec {
    private val json = Json { ignoreUnknownKeys = true }
    private val mapSerializer =
        MapSerializer(String.serializer(), DirectReachabilityRecord.serializer())

    fun encode(records: Map<String, DirectReachabilityRecord>): String =
        json.encodeToString(mapSerializer, records)

    fun decode(text: String): Map<String, DirectReachabilityRecord> = runCatching {
        json.decodeFromString(mapSerializer, text)
    }.getOrDefault(emptyMap())
}

/** In-memory mirror of the store with the repository's rollback discipline: a
 * failed persist must not split memory from disk. Only the VPN service writes,
 * so unlike [EndpointHealthRepository] there is no cross-writer reload. */
class DirectReachabilityRepository(
    private val store: DirectReachabilityStore,
    private val nowEpochSeconds: () -> Long,
) {
    private val records = mutableMapOf<String, DirectReachabilityRecord>()

    init {
        records.putAll(store.load())
    }

    fun bypassSuppressed(networkKey: String): Boolean =
        DirectReachabilityEvidence.suppressed(records[networkKey], nowEpochSeconds())

    /** Records one probe-round outcome and returns the resulting suppression
     * flag, letting the caller detect the transition that needs a reconnect. */
    fun recordProbeOutcome(networkKey: String, reachable: Boolean): Boolean {
        val now = nowEpochSeconds()
        val previous = records[networkKey]
        val base = previous ?: DirectReachabilityRecord(networkKey)
        val updated = DirectReachabilityEvidence.next(base, reachable, now)
        records[networkKey] = updated
        try {
            store.persist(records.toMap())
        } catch (_: Throwable) {
            if (previous == null) records.remove(networkKey) else records[networkKey] = previous
            return DirectReachabilityEvidence.suppressed(previous, now)
        }
        return DirectReachabilityEvidence.suppressed(updated, now)
    }
}
