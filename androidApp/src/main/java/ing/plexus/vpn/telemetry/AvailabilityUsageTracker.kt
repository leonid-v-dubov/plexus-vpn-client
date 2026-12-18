package ing.plexus.vpn.telemetry

import java.time.Instant
import java.util.UUID

/** Client-side availability clock. Raw connect and verification events cannot
 *  express how long the user actually could or could not use the tunnel, and
 *  exact session timestamps would be a behavioral timeline. This tracker keeps
 *  the timeline in memory only, accrues wall-clock seconds while observations
 *  arrive and writes nothing except coarse 15-minute bucket totals.
 *
 *  Negative evidence is deliberately buffered: whether degraded/outage time is
 *  VPN evidence often depends on a direct-internet baseline probe that finishes
 *  asynchronously after the first failure. Verified time can be emitted
 *  immediately, but degraded/outage chunks first stay memory-only. A later
 *  global/ru-only baseline publishes them, while none/unknown discards them —
 *  once seconds have merged into the durable queue they cannot be retracted
 *  honestly. */
class AvailabilityUsageTracker(
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Process-local consent/queue epoch supplied by the reporter. Measurements
     *  from before a revocation must not resurrect if consent is re-enabled
     *  while an old in-memory segment is still being transitioned. */
    private val consentGeneration: () -> Int = { 0 },
    private val sink: (template: AvailabilityEvent, verifiedSeconds: Int, degradedSeconds: Int, outageSeconds: Int) -> Unit,
) {
    private enum class State {
        Verified,
        Degraded,
        Outage,
    }

    private enum class NegativeEvidence {
        Pending,
        Evidence,
        Discarded,
    }

    private data class Segment(
        val state: State,
        val route: AvailabilityRoute,
        val network: AvailabilityNetwork,
        val startedAtSec: Long,
        val lastAccruedAtSec: Long,
        val negativeEvidence: NegativeEvidence?,
        val consentGeneration: Int,
    )

    /** One already bucketed negative-time chunk whose evidentiary status is not
     *  known yet. It intentionally carries no exact transition timestamp. */
    private data class PendingChunk(
        val state: State,
        val route: AvailabilityRoute,
        val network: AvailabilityNetwork,
        val bucketStartSec: Long,
        val seconds: Int,
        val consentGeneration: Int,
    )

    private val lock = Any()
    private var active: Segment? = null
    private val pendingNegative = mutableListOf<PendingChunk>()

    fun connectStarted(route: AvailabilityRoute, network: AvailabilityNetwork) {
        transition(State.Outage, route, network)
    }

    /** A failed attempt only ends user-visible outage measurement when the
     *  orchestrator itself has given up. While another endpoint/retry is still
     *  in flight the episode remains one continuous outage instead of a chain
     *  of misleading point failures. */
    fun connectFailed(continuesConnecting: Boolean, route: AvailabilityRoute, network: AvailabilityNetwork) {
        if (continuesConnecting) {
            transition(State.Outage, route, network)
        } else {
            end()
        }
    }

    fun connectSucceeded(route: AvailabilityRoute, network: AvailabilityNetwork) {
        transition(State.Verified, route, network)
    }

    fun passiveVerified(route: AvailabilityRoute, network: AvailabilityNetwork) {
        transition(State.Verified, route, network)
    }

    fun passiveFailed(route: AvailabilityRoute, network: AvailabilityNetwork) {
        transition(State.Degraded, route, network)
    }

    /** A live direct-internet baseline makes the buffered negative time VPN
     *  evidence. This is not a retroactive exact truth — it is the bounded
     *  approximation defined by the failure-triggered probe — but it is the
     *  only path that may publish degraded/outage seconds at all. */
    fun internetEvidenceAvailable() {
        synchronized(lock) {
            dropStaleConsentLocked()
            accrueLocked(nowSec())
            active = active?.let { segment ->
                if (isNegative(segment.state)) segment.copy(negativeEvidence = NegativeEvidence.Evidence) else segment
            }
            publishPendingLocked()
        }
    }

    /** A dead or inconclusive direct-internet baseline is not VPN downtime.
     *  Buffered negative seconds are dropped instead of being published, and
     *  the current negative segment stays non-evidence until a later positive
     *  baseline classification proves that the context changed. */
    fun internetUnavailable() {
        synchronized(lock) {
            dropStaleConsentLocked()
            accrueLocked(nowSec())
            active = active?.let { segment ->
                if (isNegative(segment.state)) segment.copy(negativeEvidence = NegativeEvidence.Discarded) else segment
            }
            pendingNegative.clear()
        }
    }

    fun end() {
        synchronized(lock) {
            dropStaleConsentLocked()
            accrueLocked(nowSec())
            active = null
        }
    }

    /** Consent revocation must forget even the memory-only pending evidence;
     *  the durable queue is cleared separately by the reporter. */
    fun reset() {
        synchronized(lock) {
            active = null
            pendingNegative.clear()
        }
    }

    private fun transition(state: State, route: AvailabilityRoute, network: AvailabilityNetwork) {
        synchronized(lock) {
            val now = nowSec()
            dropStaleConsentLocked()
            accrueLocked(now)
            val current = active
            if (current != null && current.state == state && current.route == route && current.network == network) {
                return
            }
            val evidence = when {
                !isNegative(state) -> null
                current != null && isNegative(current.state) && current.network == network ->
                    current.negativeEvidence ?: NegativeEvidence.Pending
                else -> NegativeEvidence.Pending
            }
            // A baseline probe is valid only for the network attachment it
            // measured. Once the device continues on another network — even if
            // the tunnel recovered there — older unclassified negative seconds
            // can never be retroactively proven and must stay conservative
            // non-evidence.
            pendingNegative.removeAll { it.network != network }
            active = Segment(state, route, network, now, now, evidence, consentGeneration())
        }
    }

    private fun accrueLocked(endExclusiveSec: Long) {
        val segment = active ?: return
        var cursor = segment.lastAccruedAtSec
        if (endExclusiveSec <= cursor) return
        while (cursor < endExclusiveSec) {
            val bucketStart = cursor - Math.floorMod(cursor, BucketSeconds)
            val chunkEnd = minOf(endExclusiveSec, bucketStart + BucketSeconds)
            val seconds = (chunkEnd - cursor).toInt()
            if (seconds > 0) {
                when {
                    segment.state == State.Verified ->
                        emit(segment.state, segment.route, segment.network, bucketStart, seconds, segment.consentGeneration)
                    segment.negativeEvidence == NegativeEvidence.Evidence ->
                        emit(segment.state, segment.route, segment.network, bucketStart, seconds, segment.consentGeneration)
                    segment.negativeEvidence == NegativeEvidence.Pending ->
                        pendingNegative += PendingChunk(
                            segment.state,
                            segment.route,
                            segment.network,
                            bucketStart,
                            seconds,
                            segment.consentGeneration,
                        )
                    else -> Unit
                }
            }
            cursor = chunkEnd
        }
        active = segment.copy(lastAccruedAtSec = endExclusiveSec)
    }

    private fun publishPendingLocked() {
        val generation = consentGeneration()
        for (chunk in pendingNegative) {
            if (chunk.consentGeneration == generation) {
                emit(chunk.state, chunk.route, chunk.network, chunk.bucketStartSec, chunk.seconds, chunk.consentGeneration)
            }
        }
        pendingNegative.clear()
    }

    /** A consent epoch change invalidates the whole in-memory timeline. This
     *  deliberately loses a few seconds of newly re-consented measurement too:
     *  the alternative is risking resurrection of pre-revocation evidence. */
    private fun dropStaleConsentLocked() {
        val generation = consentGeneration()
        if (active?.consentGeneration != null && active?.consentGeneration != generation) {
            active = null
        }
        pendingNegative.removeAll { it.consentGeneration != generation }
    }

    private fun emit(
        state: State,
        route: AvailabilityRoute,
        network: AvailabilityNetwork,
        bucketStartSec: Long,
        seconds: Int,
        generation: Int,
    ) {
        val heartbeat = AvailabilityHeartbeat(bucketMinutes = BucketMinutes)
        val measuredAt = Instant.ofEpochSecond(bucketStartSec).toString()
        val template = AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            measuredAt = measuredAt,
            kind = AvailabilityEvent.KindHeartbeat,
            network = network,
            route = route,
            heartbeat = heartbeat,
        )
        if (generation != consentGeneration()) return
        when (state) {
            State.Verified -> sink(template, seconds, 0, 0)
            State.Degraded -> sink(template, 0, seconds, 0)
            State.Outage -> sink(template, 0, 0, seconds)
        }
    }

    private fun isNegative(state: State): Boolean = state != State.Verified

    private fun nowSec(): Long = nowMs() / 1000L

    companion object {
        private const val BucketMinutes = 15
        private const val BucketSeconds = BucketMinutes * 60L
    }
}
