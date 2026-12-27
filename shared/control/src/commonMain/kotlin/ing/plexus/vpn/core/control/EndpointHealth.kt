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
    TunnelQuality,
    EarlyTunnelDeath,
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
    // A tunnel declared dead inside the monitor's early-death window is
    // connect-grade evidence even though the connect itself "succeeded": the
    // one-shot verification only proved the handshake, not the path's
    // durability, so it must weigh like a failed connect in the rate.
    ConnectFailureClass.EarlyTunnelDeath,
    -> true
    else -> false
}

fun ConnectFailureClass.isRetryableConnectLevel(): Boolean = isConnectLevel()

fun ConnectFailureClass.isEndpointHealthRelevant(): Boolean = when (this) {
    ConnectFailureClass.VpnInterface,
    ConnectFailureClass.Cancelled,
    // Local routing absence is a property of the device's own path, never of
    // the endpoint — including a v6 route attempted on a v6-less network.
    ConnectFailureClass.NetworkUnreachable,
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
data class EndpointPingSample(
    val atEpochSeconds: Long,
    val rttMs: Long,
)

/** Display-side windowing of entry-RTT samples. RTT is a floor property:
 * the honest value of a path is its least-queued measurement, while every
 * sample above the floor is contamination — mostly the user's own tunnel
 * traffic queuing on the same radio. Reporting the instantaneous cycle made
 * picker values jump exactly when the tunnel connected, because the radio
 * got busy for reasons unrelated to any server's quality. The windowed
 * minimum converges to the path's true propagation latency and stays stable
 * under load — the same reason BBR estimates paths by windowed min-RTT —
 * while genuine degradation still surfaces because confirming samples stop
 * arriving and the old minimum expires out of the window. Selection reads
 * the same values, which is correct there too: lanes should be compared by
 * uncontaminated path properties, not by who got probed during a quiet
 * second. */
object PingWindowPolicy {
    const val WindowSeconds = 10L * 60L

    fun trimmed(samples: List<EndpointPingSample>, nowEpochSeconds: Long): List<EndpointPingSample> =
        samples.filter { nowEpochSeconds - it.atEpochSeconds < WindowSeconds }

    fun windowedMinMs(samples: List<EndpointPingSample>, nowEpochSeconds: Long): Long? =
        trimmed(samples, nowEpochSeconds).minOfOrNull { it.rttMs }
}

/** Windowed minimum of the journal's through-tunnel verification latencies —
 * the only honest end-to-end evidence a relayed lane can have, since its
 * handshake ping covers just the visible first leg. RTT is a floor property
 * here exactly like at entry level: every sample above the floor is the
 * user's own tunnel traffic queuing on the radio, so the windowed minimum
 * converges to the propagation latency of the path. The window is far wider
 * than the entry-ping one because evidence is expensive — quality probes run
 * on a minutes-long cadence and only while connected — and because records
 * are already per-network, so aged samples do not mix paths across carriers. */
object EndToEndLatencyPolicy {
    const val WindowSeconds = 6L * 60L * 60L

    fun windowedMinMs(record: EndpointHealthRecord?, nowEpochSeconds: Long): Long? {
        if (record == null) return null
        return record.events
            .filter { it.success && it.latencyMs != null && it.latencyMs > 0L }
            .filter { nowEpochSeconds - it.atEpochSeconds < WindowSeconds }
            .minOfOrNull { it.latencyMs!! }
    }
}

@Serializable
data class EndpointHealthRecord(
    val endpointId: String,
    val networkKey: String,
    val events: List<EndpointHealthEvent> = emptyList(),
    val lastFailureAtEpochSeconds: Long? = null,
    val lastFailureClass: ConnectFailureClass? = null,
    val lastSuccessAtEpochSeconds: Long? = null,
    val lastLatencyMs: Long? = null,
    val lastTunnelQualityFailureAtEpochSeconds: Long? = null,
    val throughputSamples: List<EndpointThroughputSample> = emptyList(),
    val throughputState: EndpointThroughputState = EndpointThroughputState(),
    val pingSamples: List<EndpointPingSample> = emptyList(),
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
            lastTunnelQualityFailureAtEpochSeconds = if (!event.success &&
                event.kind == HealthEventKind.PassiveVerification &&
                event.failureClass == ConnectFailureClass.TunnelQuality
            ) {
                event.atEpochSeconds
            } else {
                lastTunnelQualityFailureAtEpochSeconds
            },
        )
    }

    fun withThroughputSample(
        sample: EndpointThroughputSample,
        state: EndpointThroughputState,
        maxSamples: Int,
    ): EndpointHealthRecord = copy(
        throughputSamples = (throughputSamples + sample).takeLast(maxSamples),
        throughputState = state,
    )

    fun withPingSample(
        sample: EndpointPingSample,
        maxSamples: Int,
    ): EndpointHealthRecord = copy(
        pingSamples = (pingSamples + sample).takeLast(maxSamples),
    )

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

    fun recentFailureRate(
        windowSize: Int,
        excludedFailureClasses: Set<ConnectFailureClass> = emptySet(),
    ): Pair<Int, Double> {
        val recent = events
            .filter { it.success || it.failureClass !in excludedFailureClasses }
            .takeLast(windowSize)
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

    /** Time-bounded route-quality demotion evidence. Binary success is
     * deliberately NOT a restore signal here: a fresh connect or one fast probe
     * is exactly the evidence shape that misses slow degradation, so the
     * penalty expires by time instead of being erased by the next passing probe.
     * The timestamp is explicit record state rather than windowed event memory:
     * ordinary passive successes would otherwise evict the journal event long
     * before the six-hour anti-reselection horizon. */
    fun qualityDegradationActive(
        nowEpochSeconds: Long?,
        ttlSeconds: Long = TunnelQualityPolicy.SelectionEvidenceTtlSeconds,
    ): Boolean {
        val failedAt = lastTunnelQualityFailureAtEpochSeconds
            ?: events.lastOrNull {
                it.kind == HealthEventKind.PassiveVerification &&
                    it.failureClass == ConnectFailureClass.TunnelQuality
            }?.atEpochSeconds
            ?: return false
        val now = nowEpochSeconds ?: return true
        return now - failedAt <= ttlSeconds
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

@Serializable
data class EndpointThroughputEventLine(
    val endpointId: String,
    val networkKey: String,
    val sample: EndpointThroughputSample,
    val verdict: ThroughputSampleVerdict,
    val referenceMbps: Double? = null,
)

/** Entry-RTT journal envelope. The payload field is deliberately named
 * `sample` without a `verdict` key: older clients probe the `sample` key first
 * and fail the throughput decode because the verdict is missing, so they skip
 * ping lines entirely instead of misparsing them as empty record snapshots and
 * wiping replayed state after a downgrade. */
@Serializable
data class EndpointPingEventLine(
    val endpointId: String,
    val networkKey: String,
    val sample: EndpointPingSample,
)

sealed interface EndpointHealthJournalLine {
    data class Snapshot(val record: EndpointHealthRecord) : EndpointHealthJournalLine
    data class Event(val line: EndpointHealthEventLine) : EndpointHealthJournalLine
    data class Throughput(val line: EndpointThroughputEventLine) : EndpointHealthJournalLine
    data class Ping(val line: EndpointPingEventLine) : EndpointHealthJournalLine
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

    fun encodeThroughputEvent(line: EndpointThroughputEventLine): String =
        json.encodeToString(EndpointThroughputEventLine.serializer(), line)

    fun encodePingEvent(line: EndpointPingEventLine): String =
        json.encodeToString(EndpointPingEventLine.serializer(), line)

    /** Journal lines are either full-record snapshots or single-event envelopes.
     * The envelope checks must come first: envelopes also carry endpointId and
     * networkKey, so they would otherwise parse as a record with an empty event
     * window and wipe replayed state. */
    fun decodeLine(line: String): EndpointHealthJournalLine? {
        val element = runCatching { json.parseToJsonElement(line) }.getOrNull()
            as? kotlinx.serialization.json.JsonObject ?: return null
        return when {
            element.containsKey("sample") && element.containsKey("verdict") -> runCatching {
                json.decodeFromString(EndpointThroughputEventLine.serializer(), line)
            }.getOrNull()?.let(EndpointHealthJournalLine::Throughput)
            element.containsKey("sample") -> runCatching {
                json.decodeFromString(EndpointPingEventLine.serializer(), line)
            }.getOrNull()?.let(EndpointHealthJournalLine::Ping)
            element.containsKey("event") -> runCatching {
                json.decodeFromString(EndpointHealthEventLine.serializer(), line)
            }.getOrNull()?.let(EndpointHealthJournalLine::Event)
            else -> decode(line)?.let(EndpointHealthJournalLine::Snapshot)
        }
    }
}

object EndpointHealthJournal {
    const val MaxStoredPingSamples: Int = 12
    /** Replays a mixed journal of snapshot and event lines in order. Event lines
     * fold into the current state through the same windowed [EndpointHealthRecord.withEvent]
     * the runtime uses, so the reloaded state matches the pre-restart one. */
    fun replay(
        lines: Sequence<String>,
        windowSize: Int,
        throughputConfig: ThroughputEvidenceConfig = ThroughputEvidenceConfig(),
    ): List<EndpointHealthRecord> {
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
                is EndpointHealthJournalLine.Throughput -> {
                    val key = "${decoded.line.networkKey}|${decoded.line.endpointId}"
                    val current = latest[key]
                        ?: EndpointHealthRecord(decoded.line.endpointId, decoded.line.networkKey)
                    val state = ThroughputEvidenceEvaluator.nextState(
                        current.throughputState,
                        decoded.line.verdict,
                        decoded.line.sample.atEpochSeconds,
                        throughputConfig,
                    )
                    latest[key] = current.withThroughputSample(
                        decoded.line.sample,
                        state,
                        throughputConfig.maxStoredSamples,
                    )
                }
                is EndpointHealthJournalLine.Ping -> {
                    val key = "${decoded.line.networkKey}|${decoded.line.endpointId}"
                    val current = latest[key]
                        ?: EndpointHealthRecord(decoded.line.endpointId, decoded.line.networkKey)
                    latest[key] = current.withPingSample(decoded.line.sample, MaxStoredPingSamples)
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
    fun appendThroughputEvent(line: EndpointThroughputEventLine)
    fun appendPingEvent(line: EndpointPingEventLine)
}

class EndpointHealthRepository(
    private val store: EndpointHealthStore,
    private val nowEpochSeconds: () -> Long,
    private val windowSize: Int = DefaultWindowSize,
    private val throughputConfig: ThroughputEvidenceConfig = ThroughputEvidenceConfig(),
) {
    private val records = linkedMapOf<String, EndpointHealthRecord>()

    init {
        reloadFromStore()
    }

    /** The journal is append-only and every writer is durable-before-return, so
     * a reload is the safe cross-writer synchronization point inside one app
     * process. Throughput verdicts need sibling samples written by both the UI
     * measurement path and the VPN service monitor. */
    fun reloadFromStore() {
        val loaded = store.load()
        records.clear()
        loaded.forEach { record -> records[record.key] = record }
    }

    fun currentEpochSeconds(): Long = nowEpochSeconds()

    fun recordThroughputSample(
        endpointId: String,
        networkKey: String,
        bytes: Long,
        durationMs: Long,
        source: ThroughputSampleSource,
        siblingEndpointIds: Set<String>,
        baselineReferenceMbps: Double? = null,
    ): EndpointHealthRecord? {
        if (bytes <= 0L || durationMs <= 0L) return recordFor(endpointId, networkKey)
        val megabitsPerSecond = bytes * 8.0 / (durationMs / 1000.0) / 1_000_000.0
        if (!megabitsPerSecond.isFinite() || megabitsPerSecond <= 0.0) return recordFor(endpointId, networkKey)
        reloadFromStore()
        val now = nowEpochSeconds()
        val sample = EndpointThroughputSample(
            atEpochSeconds = now,
            megabitsPerSecond = megabitsPerSecond,
            bytes = bytes,
            durationMs = durationMs,
            source = source,
        )
        // Sibling evidence wins whenever it exists: same-exit paths on the same
        // network are the cleanest comparison. The provider baseline is the
        // fallback reference for paths never measured against a sibling — without
        // it a hash-pinned congested relay could never accumulate poor verdicts,
        // because every sample would stay Inconclusive for lack of a reference.
        // Uniformly slow networks still do not demote everything because their
        // baseline is equally slow.
        val siblingReference = ThroughputEvidenceEvaluator.siblingReferenceMbps(
            records = records.values,
            networkKey = networkKey,
            endpointId = endpointId,
            siblingEndpointIds = siblingEndpointIds,
            nowEpochSeconds = now,
            config = throughputConfig,
        )
        val referenceMbps = siblingReference
            ?: baselineReferenceMbps?.takeIf { it.isFinite() && it > 0.0 }
        val verdict = ThroughputEvidenceEvaluator.verdictFor(sample, referenceMbps, throughputConfig)
        val key = "$networkKey|$endpointId"
        val previous = records[key]
        val base = previous ?: EndpointHealthRecord(endpointId, networkKey)
        val state = ThroughputEvidenceEvaluator.nextState(base.throughputState, verdict, now, throughputConfig)
        val updated = base.withThroughputSample(sample, state, throughputConfig.maxStoredSamples)
        records[key] = updated
        try {
            store.appendThroughputEvent(
                EndpointThroughputEventLine(
                    endpointId = endpointId,
                    networkKey = networkKey,
                    sample = sample,
                    verdict = verdict,
                    referenceMbps = referenceMbps,
                ),
            )
        } catch (_: Throwable) {
            // Keep memory and disk together exactly like connectivity events.
            if (previous == null) records.remove(key) else records[key] = previous
            return previous
        }
        return updated
    }

    /** Entry-RTT evidence for the relay ping pool. Ping samples are locality
     * input only: they never carry server names (endpoint ids are transport
     * hashes) and never override quality evidence in ordering. */
    fun recordPingSample(
        endpointId: String,
        networkKey: String,
        rttMs: Long,
    ): EndpointHealthRecord? {
        if (rttMs <= 0L) return recordFor(endpointId, networkKey)
        reloadFromStore()
        val now = nowEpochSeconds()
        val sample = EndpointPingSample(atEpochSeconds = now, rttMs = rttMs)
        val key = "$networkKey|$endpointId"
        val previous = records[key]
        val base = previous ?: EndpointHealthRecord(endpointId, networkKey)
        val updated = base.withPingSample(sample, EndpointHealthJournal.MaxStoredPingSamples)
        records[key] = updated
        try {
            store.appendPingEvent(EndpointPingEventLine(endpointId, networkKey, sample))
        } catch (_: Throwable) {
            if (previous == null) records.remove(key) else records[key] = previous
            return previous
        }
        return updated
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
