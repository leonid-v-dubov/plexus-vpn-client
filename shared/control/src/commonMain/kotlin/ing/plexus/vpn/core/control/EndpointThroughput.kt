package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import kotlinx.serialization.Serializable

/** Throughput evidence is local path-quality evidence, never a credential or a
 * network identifier beyond the already-hashed health network key. Samples are
 * compared only against same-exit siblings on the same network: a uniformly slow
 * network must not demote every path, while a path that is materially slower
 * than a demonstrated sibling can be demoted after repeated evidence. */
@Serializable
enum class ThroughputSampleSource {
    PassiveTraffic,
    ExplicitSpeedTest,
}

@Serializable
enum class ThroughputSampleVerdict {
    Poor,
    Good,
    Inconclusive,
}

@Serializable
data class EndpointThroughputSample(
    val atEpochSeconds: Long,
    val megabitsPerSecond: Double,
    val bytes: Long,
    val durationMs: Long,
    val source: ThroughputSampleSource,
)

@Serializable
data class EndpointThroughputState(
    val consecutivePoor: Int = 0,
    val consecutiveGood: Int = 0,
    val demoted: Boolean = false,
    val demotedAtEpochSeconds: Long? = null,
)

data class ThroughputEvidenceConfig(
    val evidenceTtlSeconds: Long = 3L * 24L * 60L * 60L,
    val referenceWindowSamples: Int = 3,
    val maxStoredSamples: Int = 24,
    val poorRatio: Double = 0.45,
    val restoreRatio: Double = 0.75,
    val minimumAbsoluteGapMbps: Double = 2.0,
    val requiredConsecutivePoor: Int = 3,
    val requiredConsecutiveGood: Int = 3,
)

object ThroughputEvidenceEvaluator {
    fun representativeThroughputMbps(
        record: EndpointHealthRecord,
        nowEpochSeconds: Long,
        config: ThroughputEvidenceConfig,
    ): Double? {
        val values = record.throughputSamples
            .filter { nowEpochSeconds - it.atEpochSeconds <= config.evidenceTtlSeconds }
            .sortedBy { it.atEpochSeconds }
            .takeLast(config.referenceWindowSamples)
            .map { it.megabitsPerSecond }
            .filter { it.isFinite() && it > 0.0 }
            .sorted()
        if (values.isEmpty()) return null
        val middle = values.size / 2
        return if (values.size % 2 == 1) {
            values[middle]
        } else {
            (values[middle - 1] + values[middle]) / 2.0
        }
    }

    /** The reference is the best representative sibling throughput observed on
     * this network. Median-per-endpoint suppresses one-off passive spikes, while
     * a single explicit speedtest still counts because it is a deliberate
     * capacity measurement. */
    fun siblingReferenceMbps(
        records: Collection<EndpointHealthRecord>,
        networkKey: String,
        endpointId: String,
        siblingEndpointIds: Set<String>,
        nowEpochSeconds: Long,
        config: ThroughputEvidenceConfig,
    ): Double? = records
        .asSequence()
        .filter { it.networkKey == networkKey }
        .filter { it.endpointId != endpointId && it.endpointId in siblingEndpointIds }
        .mapNotNull { representativeThroughputMbps(it, nowEpochSeconds, config) }
        .maxOrNull()

    fun verdictFor(
        sample: EndpointThroughputSample,
        referenceMbps: Double?,
        config: ThroughputEvidenceConfig,
    ): ThroughputSampleVerdict {
        val reference = referenceMbps?.takeIf { it.isFinite() && it > 0.0 } ?: return ThroughputSampleVerdict.Inconclusive
        if (!sample.megabitsPerSecond.isFinite() || sample.megabitsPerSecond <= 0.0) return ThroughputSampleVerdict.Inconclusive
        val ratio = sample.megabitsPerSecond / reference
        val gap = reference - sample.megabitsPerSecond
        return when {
            ratio <= config.poorRatio && gap >= config.minimumAbsoluteGapMbps -> ThroughputSampleVerdict.Poor
            ratio >= config.restoreRatio || gap < config.minimumAbsoluteGapMbps -> ThroughputSampleVerdict.Good
            else -> ThroughputSampleVerdict.Inconclusive
        }
    }

    fun effectiveState(
        state: EndpointThroughputState,
        nowEpochSeconds: Long,
        config: ThroughputEvidenceConfig,
    ): EndpointThroughputState {
        if (!state.demoted) return state
        val demotedAt = state.demotedAtEpochSeconds ?: return EndpointThroughputState()
        if (nowEpochSeconds - demotedAt < config.evidenceTtlSeconds) return state
        return EndpointThroughputState()
    }

    fun nextState(
        previous: EndpointThroughputState,
        verdict: ThroughputSampleVerdict,
        nowEpochSeconds: Long,
        config: ThroughputEvidenceConfig,
    ): EndpointThroughputState {
        val state = effectiveState(previous, nowEpochSeconds, config)
        return when (verdict) {
            ThroughputSampleVerdict.Poor -> {
                val poor = state.consecutivePoor + 1
                val demoted = state.demoted || poor >= config.requiredConsecutivePoor
                state.copy(
                    consecutivePoor = poor,
                    consecutiveGood = 0,
                    demoted = demoted,
                    demotedAtEpochSeconds = if (demoted) nowEpochSeconds else null,
                )
            }
            ThroughputSampleVerdict.Good -> {
                val good = state.consecutiveGood + 1
                if (state.demoted && good >= config.requiredConsecutiveGood) {
                    EndpointThroughputState()
                } else {
                    state.copy(
                        consecutivePoor = 0,
                        consecutiveGood = good,
                    )
                }
            }
            ThroughputSampleVerdict.Inconclusive -> state.copy(
                consecutivePoor = 0,
                consecutiveGood = 0,
            )
        }
    }
}

/** Fixed-window passive byte counter. The window is deliberately long and the
 * byte floor deliberately high enough that messenger-style background sync is
 * not evidence; repeated qualifying windows are then still subject to the
 * three-sample demotion hysteresis. Counter resets are explicit because the
 * caller must restart attribution whenever the active endpoint or physical
 * network changes. */
class PassiveThroughputWindowCounter(
    private val windowMs: Long = 60_000L,
    private val minimumWindowBytes: Long = 6L * 1024L * 1024L,
) {
    data class CompletedWindow(
        val bytes: Long,
        val durationMs: Long,
    ) {
        val megabitsPerSecond: Double
            get() = if (durationMs <= 0L) 0.0 else bytes * 8.0 / (durationMs / 1000.0) / 1_000_000.0
    }

    private var windowStartBytes: Long? = null
    private var windowStartedAtMs: Long = 0L

    fun reset() {
        windowStartBytes = null
        windowStartedAtMs = 0L
    }

    fun observe(totalBytes: Long, atMs: Long): CompletedWindow? {
        if (totalBytes < 0L) {
            reset()
            return null
        }
        val startBytes = windowStartBytes
        if (startBytes == null || totalBytes < startBytes) {
            windowStartBytes = totalBytes
            windowStartedAtMs = atMs
            return null
        }
        val elapsed = atMs - windowStartedAtMs
        if (elapsed < windowMs) return null
        val bytes = totalBytes - startBytes
        windowStartBytes = totalBytes
        windowStartedAtMs = atMs
        if (elapsed <= 0L || bytes < minimumWindowBytes) return null
        return CompletedWindow(bytes = bytes, durationMs = elapsed)
    }
}

data class ThroughputMeasurementAttribution(
    val endpointId: String,
    val networkKey: String,
)

object ThroughputEvidenceAttribution {
    fun beginSpeedTest(
        activeEndpointId: String?,
        networkKey: String,
        tunnelActive: Boolean,
    ): ThroughputMeasurementAttribution? {
        if (!tunnelActive) return null
        val endpointId = activeEndpointId?.takeIf { it.isNotBlank() } ?: return null
        return ThroughputMeasurementAttribution(endpointId, networkKey)
    }

    /** A measurement whose endpoint or physical network changed midway has no
     * single honest owner. Discarding it is preferable to attributing one path
     * with another path's bytes. */
    fun completeSpeedTest(
        start: ThroughputMeasurementAttribution?,
        activeEndpointId: String?,
        networkKey: String,
        tunnelActive: Boolean,
    ): ThroughputMeasurementAttribution? {
        if (!tunnelActive || start == null) return null
        return start.takeIf { it.endpointId == activeEndpointId && it.networkKey == networkKey }
    }

    fun siblingEndpointIds(endpoints: List<Endpoint>, endpointId: String): Set<String>? {
        val endpoint = endpoints.firstOrNull { it.id == endpointId } ?: return null
        return endpoints
            .filter { TransportFailoverPolicy.sameExit(it, endpoint) }
            .map { it.id }
            .toSet()
    }
}
