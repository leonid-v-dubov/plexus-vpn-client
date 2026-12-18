package ing.plexus.vpn.telemetry

import android.content.Context
import android.util.Log
import java.io.File
import java.time.Instant

/**
 * Durable local queue of opted-in availability measurements waiting for upload.
 * The file holds only the coarse report shape — no credentials, endpoint ids,
 * network names or account references — and exists exactly for the honest-
 * delivery promise: a measurement taken while the API is unreachable must
 * survive until connectivity to it recovers, then upload with its original
 * measurement time. Mutations rewrite the whole small file atomically; the
 * queue is bounded both in count and in age so a permanently unreachable API
 * never grows storage or uploads stale noise.
 */
class AvailabilityQueue(context: Context) {
    private val file = File(context.filesDir, FileName)

    fun pending(): List<AvailabilityEvent> = synchronized(Lock) {
        readLocked()
    }

    fun append(event: AvailabilityEvent) {
        synchronized(Lock) {
            val events = readLocked() + event
            writeLocked(pruneLocked(events))
        }
    }

    /** Increments one counter of the open heartbeat bucket with the same
     *  identity, or starts the bucket when none is pending. Buckets already
     *  uploaded are gone from the queue, so a tick landing after an upload
     *  boundary simply opens a fresh partial bucket — server-side aggregation
     *  sums them back together. */
    fun incrementHeartbeat(template: AvailabilityEvent, counter: HeartbeatCounter) {
        updateHeartbeat(template) { heartbeat -> increment(heartbeat, counter) }
    }

    /** Adds a classification subset only to a bucket row that is still pending.
     *  Unlike the primary counters, a late baseline correction must never
     *  recreate a bucket after the original measurement already uploaded. */
    fun incrementExistingHeartbeat(template: AvailabilityEvent, counter: HeartbeatCounter): Boolean {
        synchronized(Lock) {
            val events = readLocked().toMutableList()
            val key = template.heartbeatKey ?: return false
            val index = events.indexOfFirst { it.heartbeatKey == key }
            if (index < 0) return false
            val current = events[index]
            events[index] = current.copy(heartbeat = increment(current.heartbeat ?: AvailabilityHeartbeat(), counter))
            writeLocked(pruneLocked(events))
            return true
        }
    }

    private fun increment(heartbeat: AvailabilityHeartbeat, counter: HeartbeatCounter): AvailabilityHeartbeat =
        when (counter) {
            HeartbeatCounter.VerifyOk -> heartbeat.copy(verifyOk = heartbeat.verifyOk + 1)
            HeartbeatCounter.VerifyFailed -> heartbeat.copy(verifyFailed = heartbeat.verifyFailed + 1)
            HeartbeatCounter.TrafficProven -> heartbeat.copy(trafficProven = heartbeat.trafficProven + 1)
            HeartbeatCounter.VerifyFailedNoInternet ->
                heartbeat.copy(verifyFailedNoInternet = heartbeat.verifyFailedNoInternet + 1)
            HeartbeatCounter.VerifyFailedInternetUnknown ->
                heartbeat.copy(verifyFailedInternetUnknown = heartbeat.verifyFailedInternetUnknown + 1)
        }

    /** Adds client-side aggregated state seconds to the coarse heartbeat bucket.
     *  The runtime tracker passes only bucket totals; exact transition times stay
     *  in memory and never become wire data. */
    fun addHeartbeatDurations(
        template: AvailabilityEvent,
        verifiedSeconds: Int = 0,
        degradedSeconds: Int = 0,
        outageSeconds: Int = 0,
    ) {
        if (verifiedSeconds <= 0 && degradedSeconds <= 0 && outageSeconds <= 0) return
        updateHeartbeat(template) { heartbeat ->
            heartbeat.copy(
                verifiedSeconds = heartbeat.verifiedSeconds + verifiedSeconds,
                degradedSeconds = heartbeat.degradedSeconds + degradedSeconds,
                outageSeconds = heartbeat.outageSeconds + outageSeconds,
            )
        }
    }

    /** Backfills the asynchronous direct-internet baseline onto a still-pending
     *  connect measurement. If the row already uploaded, the classification is
     *  simply absent — an honest unknown, never a fabricated positive. */
    fun updateConnectInternetState(eventId: String, internetState: String) {
        synchronized(Lock) {
            var changed = false
            val updated = readLocked().map { event ->
                if (event.id == eventId && event.kind == AvailabilityEvent.KindConnect && event.connect != null) {
                    changed = true
                    event.copy(connect = event.connect.copy(internetState = internetState))
                } else {
                    event
                }
            }
            if (changed) writeLocked(pruneLocked(updated))
        }
    }

    private fun updateHeartbeat(template: AvailabilityEvent, transform: (AvailabilityHeartbeat) -> AvailabilityHeartbeat) {
        synchronized(Lock) {
            val events = readLocked().toMutableList()
            val key = template.heartbeatKey ?: return
            val index = events.indexOfFirst { it.heartbeatKey == key }
            if (index < 0) {
                events += template.copy(heartbeat = transform(AvailabilityHeartbeat()))
            } else {
                val current = events[index]
                events[index] = current.copy(heartbeat = transform(current.heartbeat ?: AvailabilityHeartbeat()))
            }
            writeLocked(pruneLocked(events))
        }
    }

    /** Delivered events leave the queue for good — the server owns dedupe of
     *  the rare borderline retry through the event id. */
    fun markUploaded(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(Lock) {
            writeLocked(readLocked().filterNot { it.id in ids })
        }
    }

    /** A failed upload attempt is part of the measurement's honest story:
     *  attempts count every try, and [onlineValidated] records whether the
     *  device otherwise had working internet while our API was unreachable —
     *  the exact "internet existed but the site could not be reached" case the
     *  dashboard must not lose. */
    fun markUploadFailed(ids: Set<String>, onlineValidated: Boolean) {
        if (ids.isEmpty()) return
        synchronized(Lock) {
            val updated = readLocked().map { event ->
                if (event.id !in ids) {
                    event
                } else {
                    event.copy(
                        delivery = event.delivery.copy(
                            uploadAttempts = event.delivery.uploadAttempts + 1,
                            blockedWhileOnline = event.delivery.blockedWhileOnline || onlineValidated,
                        ),
                    )
                }
            }
            writeLocked(updated)
        }
    }

    fun clear() {
        synchronized(Lock) {
            file.delete()
        }
    }

    enum class HeartbeatCounter {
        VerifyOk,
        VerifyFailed,
        TrafficProven,
        VerifyFailedNoInternet,
        VerifyFailedInternetUnknown,
    }

    private fun pruneLocked(events: List<AvailabilityEvent>): List<AvailabilityEvent> {
        // Age pruning honours the honest-delivery promise without letting a
        // permanently unreachable API upload stale noise: the server discards
        // measurements older than its 35-day evidence window anyway, so the
        // queue drops them a little earlier instead of burning the upload.
        val cutoff = Instant.ofEpochMilli(System.currentTimeMillis() - MaxAgeMs)
        val fresh = events.filter { event ->
            runCatching { Instant.parse(event.measuredAt).isAfter(cutoff) }.getOrDefault(false)
        }
        // File order is append order, which is monotonic enough for a bounded
        // FIFO queue — dropping the oldest entries of an overfull queue is the
        // documented shape-loss tradeoff of an unreachable API.
        return if (fresh.size <= MaxEvents) fresh else fresh.takeLast(MaxEvents)
    }

    private fun readLocked(): List<AvailabilityEvent> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().mapNotNull(AvailabilityWire::decodeEvent)
        }.getOrDefault(emptyList())
    }

    private fun writeLocked(events: List<AvailabilityEvent>) {
        val body = events.joinToString("") { AvailabilityWire.encodeEvent(it) + "\n" }
        val temp = File(file.parentFile, "$FileName.tmp")
        try {
            temp.writeText(body, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(body, Charsets.UTF_8)
                temp.delete()
            }
        } catch (error: Throwable) {
            // Queue I/O failure must never break the connect/monitor paths that
            // record into it — availability reporting is observability, not a
            // load-bearing part of the tunnel.
            Log.w(LogTag, "availability queue write failed: ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val FileName = "availability-queue.jsonl"
        private const val LogTag = "AvailabilityQueue"
        private const val MaxEvents = 400
        private const val MaxAgeMs = 30L * 24 * 60 * 60 * 1000
        private val Lock = Any()
    }
}
