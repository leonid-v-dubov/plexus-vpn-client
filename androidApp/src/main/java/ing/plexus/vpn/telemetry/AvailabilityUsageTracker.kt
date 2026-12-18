package ing.plexus.vpn.telemetry

import java.time.Instant
import java.util.UUID

/** Client-side availability clock. Raw connect and verification events cannot
 *  express how long the user actually could or could not use the tunnel, and
 *  exact session timestamps would be a behavioral timeline. This tracker keeps
 *  the timeline in memory only, accrues wall-clock seconds while observations
 *  arrive and writes nothing except coarse 15-minute bucket totals. */
class AvailabilityUsageTracker(
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sink: (template: AvailabilityEvent, verifiedSeconds: Int, degradedSeconds: Int, outageSeconds: Int) -> Unit,
) {
    private enum class State {
        Verified,
        Degraded,
        Outage,
    }

    private data class Segment(
        val state: State,
        val route: AvailabilityRoute,
        val network: AvailabilityNetwork,
        val startedAtSec: Long,
        val lastAccruedAtSec: Long,
    )

    private val lock = Any()
    private var active: Segment? = null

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

    /** A dead direct-Internet baseline is not VPN downtime. The already
     *  accrued seconds remain an honest pre-classification approximation, but
     *  the clock must stop as soon as that context is known. */
    fun internetUnavailable() {
        end()
    }

    fun end() {
        synchronized(lock) {
            accrueLocked(nowSec())
            active = null
        }
    }

    private fun transition(state: State, route: AvailabilityRoute, network: AvailabilityNetwork) {
        synchronized(lock) {
            val now = nowSec()
            accrueLocked(now)
            val current = active
            if (current != null && current.state == state && current.route == route && current.network == network) {
                return
            }
            active = Segment(state, route, network, now, now)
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
            if (seconds > 0) emit(segment, bucketStart, seconds)
            cursor = chunkEnd
        }
        active = segment.copy(lastAccruedAtSec = endExclusiveSec)
    }

    private fun emit(segment: Segment, bucketStartSec: Long, seconds: Int) {
        val heartbeat = AvailabilityHeartbeat(bucketMinutes = BucketMinutes)
        val measuredAt = Instant.ofEpochSecond(bucketStartSec).toString()
        val template = AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            measuredAt = measuredAt,
            kind = AvailabilityEvent.KindHeartbeat,
            network = segment.network,
            route = segment.route,
            heartbeat = heartbeat,
        )
        when (segment.state) {
            State.Verified -> sink(template, seconds, 0, 0)
            State.Degraded -> sink(template, 0, seconds, 0)
            State.Outage -> sink(template, 0, 0, seconds)
        }
    }

    private fun nowSec(): Long = nowMs() / 1000L

    companion object {
        private const val BucketMinutes = 15
        private const val BucketSeconds = BucketMinutes * 60L
    }
}
