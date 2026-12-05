package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.EndpointHealth
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Endpoint-local evidence only. Records deliberately contain no server names,
 * UUIDs, subscription data or network names; endpoint ids are stable transport
 * hashes and network keys are already coarse or hashed by the platform layer. */
@Serializable
enum class ConnectFailureClass {
    ConnectRefused,
    ConnectTimeout,
    NetworkUnreachable,
    TlsHandshake,
    TunnelVerification,
    EngineCrash,
    ConfigInvalid,
    VpnInterface,
    Cancelled,
    Unknown,
}

fun ConnectFailureClass.isConnectLevel(): Boolean = when (this) {
    ConnectFailureClass.ConnectRefused,
    ConnectFailureClass.ConnectTimeout,
    ConnectFailureClass.NetworkUnreachable,
    -> true
    else -> false
}

fun ConnectFailureClass.isRetryableConnectLevel(): Boolean = isConnectLevel()

fun ConnectFailureClass.isEndpointHealthRelevant(): Boolean = when (this) {
    ConnectFailureClass.VpnInterface,
    ConnectFailureClass.Cancelled,
    -> false
    else -> true
}

@Serializable
enum class HealthEventKind {
    ConnectAttempt,
    PassiveVerification,
}

@Serializable
data class EndpointHealthEvent(
    val atEpochSeconds: Long,
    val kind: HealthEventKind,
    val success: Boolean,
    val failureClass: ConnectFailureClass? = null,
    val latencyMs: Long? = null,
)

@Serializable
data class EndpointHealthRecord(
    val endpointId: String,
    val networkKey: String,
    val events: List<EndpointHealthEvent> = emptyList(),
    val lastFailureAtEpochSeconds: Long? = null,
    val lastFailureClass: ConnectFailureClass? = null,
    val lastSuccessAtEpochSeconds: Long? = null,
    val lastLatencyMs: Long? = null,
) {
    val key: String get() = "$networkKey|$endpointId"

    fun withEvent(event: EndpointHealthEvent, windowSize: Int): EndpointHealthRecord {
        val all = events + event
        val connectEvents = all.filter { it.kind == HealthEventKind.ConnectAttempt }.takeLast(windowSize)
        val passiveEvents = all.filter { it.kind == HealthEventKind.PassiveVerification }.takeLast(windowSize)
        val bounded = (connectEvents + passiveEvents).sortedBy { it.atEpochSeconds }
        return copy(
            events = bounded,
            lastFailureAtEpochSeconds = if (event.success) lastFailureAtEpochSeconds else event.atEpochSeconds,
            lastFailureClass = if (event.success) lastFailureClass else event.failureClass,
            lastSuccessAtEpochSeconds = if (event.success) event.atEpochSeconds else lastSuccessAtEpochSeconds,
            lastLatencyMs = event.latencyMs ?: lastLatencyMs,
        )
    }

    fun connectAttempts(windowSize: Int): List<EndpointHealthEvent> =
        events.filter { it.kind == HealthEventKind.ConnectAttempt }.takeLast(windowSize)

    fun connectFailureRate(windowSize: Int): Pair<Int, Double> {
        val attempts = connectAttempts(windowSize)
        if (attempts.isEmpty()) return 0 to 0.0
        val failures = attempts.count { event ->
            !event.success && event.failureClass?.isConnectLevel() == true
        }
        return attempts.size to failures.toDouble() / attempts.size.toDouble()
    }

    fun recentFailureRate(windowSize: Int): Pair<Int, Double> {
        val recent = events.takeLast(windowSize)
        if (recent.isEmpty()) return 0 to 0.0
        val failures = recent.count { !it.success }
        return recent.size to failures.toDouble() / recent.size.toDouble()
    }

    fun displayHealth(windowSize: Int): EndpointHealth {
        if (events.isEmpty()) return EndpointHealth.Unknown
        val (connectAttemptCount, connectRate) = connectFailureRate(windowSize)
        val (_, recentRate) = recentFailureRate(windowSize)
        return when {
            connectAttemptCount >= 4 && connectRate >= 0.5 -> EndpointHealth.Down
            connectAttemptCount >= 4 && connectRate >= 0.3 -> EndpointHealth.Degraded
            recentRate >= 0.5 -> EndpointHealth.Degraded
            else -> EndpointHealth.Good
        }
    }
}

/** Single-event journal envelope. Appending one event per line instead of the
 * whole record keeps the journal write volume flat instead of growing with the
 * embedded event window; compaction snapshots still write full record lines. */
@Serializable
data class EndpointHealthEventLine(
    val endpointId: String,
    val networkKey: String,
    val event: EndpointHealthEvent,
)

sealed interface EndpointHealthJournalLine {
    data class Snapshot(val record: EndpointHealthRecord) : EndpointHealthJournalLine
    data class Event(val line: EndpointHealthEventLine) : EndpointHealthJournalLine
}

object EndpointHealthCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(record: EndpointHealthRecord): String =
        json.encodeToString(EndpointHealthRecord.serializer(), record)

    fun decode(line: String): EndpointHealthRecord? = runCatching {
        json.decodeFromString(EndpointHealthRecord.serializer(), line)
    }.getOrNull()

    fun encodeEvent(line: EndpointHealthEventLine): String =
        json.encodeToString(EndpointHealthEventLine.serializer(), line)

    /** Journal lines are either full-record snapshots or single-event envelopes.
     * The envelope check must come first: envelopes also carry endpointId and
     * networkKey, so they would otherwise parse as a record with an empty event
     * window and wipe replayed state. */
    fun decodeLine(line: String): EndpointHealthJournalLine? {
        val element = runCatching { json.parseToJsonElement(line) }.getOrNull()
            as? kotlinx.serialization.json.JsonObject ?: return null
        return if (element.containsKey("event")) {
            runCatching {
                json.decodeFromString(EndpointHealthEventLine.serializer(), line)
            }.getOrNull()?.let(EndpointHealthJournalLine::Event)
        } else {
            decode(line)?.let(EndpointHealthJournalLine::Snapshot)
        }
    }
}

object EndpointHealthJournal {
    /** Replays a mixed journal of snapshot and event lines in order. Event lines
     * fold into the current state through the same windowed [EndpointHealthRecord.withEvent]
     * the runtime uses, so the reloaded state matches the pre-restart one. */
    fun replay(lines: Sequence<String>, windowSize: Int): List<EndpointHealthRecord> {
        val latest = linkedMapOf<String, EndpointHealthRecord>()
        for (line in lines) {
            when (val decoded = EndpointHealthCodec.decodeLine(line)) {
                is EndpointHealthJournalLine.Snapshot -> latest[decoded.record.key] = decoded.record
                is EndpointHealthJournalLine.Event -> {
                    val key = "${decoded.line.networkKey}|${decoded.line.endpointId}"
                    val current = latest[key]
                        ?: EndpointHealthRecord(decoded.line.endpointId, decoded.line.networkKey)
                    latest[key] = current.withEvent(decoded.line.event, windowSize)
                }
                null -> Unit
            }
        }
        return latest.values.toList()
    }
}

/** Append-oriented platform port. Implementations may compact old lines, but
 * every mutation must be durable before returning so health survives process death. */
interface EndpointHealthStore {
    fun load(): List<EndpointHealthRecord>
    fun appendEvent(endpointId: String, networkKey: String, event: EndpointHealthEvent)
}

class EndpointHealthRepository(
    private val store: EndpointHealthStore,
    private val nowEpochSeconds: () -> Long,
    private val windowSize: Int = DefaultWindowSize,
) {
    private val records = linkedMapOf<String, EndpointHealthRecord>()

    init {
        store.load().forEach { record -> records[record.key] = record }
    }

    fun recordConnectSuccess(endpointId: String, networkKey: String, latencyMs: Long?) =
        record(endpointId, networkKey, HealthEventKind.ConnectAttempt, true, null, latencyMs)

    fun recordConnectFailure(endpointId: String, networkKey: String, failureClass: ConnectFailureClass) {
        if (!failureClass.isEndpointHealthRelevant()) return
        record(endpointId, networkKey, HealthEventKind.ConnectAttempt, false, failureClass, null)
    }

    fun recordPassiveSuccess(endpointId: String, networkKey: String, latencyMs: Long?) =
        record(endpointId, networkKey, HealthEventKind.PassiveVerification, true, null, latencyMs)

    fun recordPassiveFailure(endpointId: String, networkKey: String, failureClass: ConnectFailureClass) {
        if (!failureClass.isEndpointHealthRelevant()) return
        record(endpointId, networkKey, HealthEventKind.PassiveVerification, false, failureClass, null)
    }

    fun recordFor(endpointId: String, networkKey: String): EndpointHealthRecord? =
        records["$networkKey|$endpointId"]

    fun all(): List<EndpointHealthRecord> = records.values.toList()

    private fun record(
        endpointId: String,
        networkKey: String,
        kind: HealthEventKind,
        success: Boolean,
        failureClass: ConnectFailureClass?,
        latencyMs: Long?,
    ): EndpointHealthRecord {
        val key = "$networkKey|$endpointId"
        val event = EndpointHealthEvent(
            atEpochSeconds = nowEpochSeconds(),
            kind = kind,
            success = success,
            failureClass = if (success) null else failureClass,
            latencyMs = latencyMs,
        )
        val previous = records[key]
        val updated = (previous ?: EndpointHealthRecord(endpointId, networkKey)).withEvent(event, windowSize)
        records[key] = updated
        try {
            store.appendEvent(endpointId, networkKey, event)
        } catch (_: Throwable) {
            // The store contract is durable-before-return; a failed append must
            // not split memory from disk, so the in-memory update rolls back too.
            if (previous == null) records.remove(key) else records[key] = previous
            return previous ?: updated
        }
        return updated
    }

    companion object {
        /** Storage-window default shared with journal replay implementations so
         * folded-on-load state matches the runtime window. */
        const val DefaultWindowSize = 20
    }
}

object ConnectFailureClassifier {
    fun classifyMessage(message: String?): ConnectFailureClass {
        val text = message?.lowercase().orEmpty()
        return when {
            text.isBlank() -> ConnectFailureClass.Unknown
            "handshake" in text || "tls" in text || "reality" in text -> ConnectFailureClass.TlsHandshake
            "refused" in text || "econnrefused" in text -> ConnectFailureClass.ConnectRefused
            "no route" in text || "unreachable" in text || "unknownhost" in text -> ConnectFailureClass.NetworkUnreachable
            "timeout" in text || "timed out" in text || "i/o timeout" in text -> ConnectFailureClass.ConnectTimeout
            "cancel" in text -> ConnectFailureClass.Cancelled
            else -> ConnectFailureClass.Unknown
        }
    }
}
