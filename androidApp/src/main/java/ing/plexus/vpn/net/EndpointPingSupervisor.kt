package ing.plexus.vpn.net

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.core.control.EndpointHealthRepository
import ing.plexus.vpn.core.control.EndpointPingSample
import ing.plexus.vpn.core.control.PingWindowPolicy
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.storage.JsonlEndpointHealthStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

/** Owns the entry-RTT measurement lifecycle: the periodic probe loop, the
 * per-entry sliding sample windows behind the displayed values and the
 * journal seeding that restores them across process death.
 *
 * Extracted from the activity so the probe cadence, network-change
 * invalidation and windowing policy live in one testable place. The display
 * never reads raw cycle results: it reads the windowed minimum, so
 * connecting the tunnel (and loading the radio) no longer makes every
 * server's number jump for reasons unrelated to server quality.
 *
 * Compose state is deliberate: the values render directly in the endpoint
 * list, and this class is created once per activity, so exposing snapshot
 * state keeps the read sites free of collection boilerplate. */
class EndpointPingSupervisor(
    private val scope: CoroutineScope,
    private val networkIdentityProvider: AndroidNetworkIdentityProvider,
    private val healthStore: JsonlEndpointHealthStore,
    private val healthRepository: EndpointHealthRepository,
    private val prober: EndpointPingProber = EndpointPingProber(),
    private val refreshMs: Long = DefaultRefreshMs,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    /** Displayed entry RTTs keyed by endpoint id. Absence is honest: a group
     * whose samples all expired — persistent probe failure outliving the
     * window — loses its value rather than displaying a stale one. */
    var pings by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** Per-entry sliding sample windows keyed by host:port group, fed by the
     * probe loop and seeded from the journal. */
    private val windows = mutableMapOf<String, List<EndpointPingSample>>()
    private var loopJob: Job? = null

    /** Starts the refresh loop; idempotent. `endpointsProvider` supplies the
     * current subscription endpoints, `measurementActive` suppresses probing
     * while a speed test owns the path. Entry RTTs are a property of the
     * network they were measured on: switching wifi<->mobile invalidates
     * every cached value, and the journal reseeds whatever the new network
     * knows. */
    fun start(
        endpointsProvider: () -> List<Endpoint>?,
        measurementActive: () -> Boolean,
    ) {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            var seedNetworkKey: String? = null
            while (isActive) {
                val endpoints = endpointsProvider()
                val networkKey = networkIdentityProvider.currentNetworkKey()
                if (networkKey != seedNetworkKey) {
                    pings = emptyMap()
                    windows.clear()
                    if (endpoints != null) {
                        seedFromJournal(endpoints)
                        seedNetworkKey = networkKey
                    }
                }
                if (endpoints != null && !measurementActive()) {
                    probeAllEntryGroups(endpoints)
                }
                delay(refreshMs)
            }
        }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
    }

    /** Probes one variant per physical entry group (host:port) and fans the
     * result out to every sibling variant sharing that entry. A TCP handshake
     * RTT is a property of the entry address — decoy and lane variants of the
     * same box share it exactly. Probing only the visible rows starved every
     * hidden variant, so each representative flip (active-wins) stranded the
     * row with no value at all. The sample also lands in the health journal,
     * which doubles as the relay-pool evidence the rendezvous selection
     * reads. */
    internal suspend fun probeAllEntryGroups(endpoints: List<Endpoint>) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val groups = endpoints
            .filter { it.server.isNotBlank() && it.port in 1..65535 }
            .groupBy { it.server.lowercase() + ":" + it.port }
        coroutineScope {
            // Fleet growth means a sweep can fan out to dozens of concurrent
            // handshakes; the cap keeps the burst inside what a flaky radio
            // can actually service, at the price of a slightly longer sweep —
            // honest ordering beats a thundering herd of timeouts.
            val permits = kotlinx.coroutines.sync.Semaphore(MaxConcurrentProbes)
            groups.entries.map { (key, group) ->
                async {
                    val rtt = permits.withPermit { prober.probe(group.first()) }
                    val nowSec = nowEpochSeconds()
                    val window = windows[key].orEmpty().let { existing ->
                        if (rtt != null) {
                            existing + EndpointPingSample(nowSec, rtt)
                        } else {
                            existing
                        }
                    }
                    val trimmed = PingWindowPolicy.trimmed(window, nowSec)
                    windows[key] = trimmed
                    val minMs = trimmed.minOfOrNull { it.rttMs }?.toInt()
                    pings = if (minMs != null) {
                        pings + group.associate { it.id to minMs }
                    } else {
                        pings - group.map { it.id }.toSet()
                    }
                    // The sample is only evidence for the network the
                    // handshake actually ran on. Queued probes can outlive a
                    // network switch mid-sweep (the cap makes queueing the
                    // norm, not the exception), so re-check before writing:
                    // a sample measured after the switch must never land in
                    // the old network's journal — relay selection reads it
                    // as per-network evidence.
                    if (rtt != null && networkIdentityProvider.currentNetworkKey() == networkKey) {
                        healthRepository.recordPingSample(group.first().id, networkKey, rtt)
                    }
                }
            }.awaitAll()
        }
    }

    /** Seeds the sliding windows — and through them the displayed values —
     * from the journal's durable samples. Grouping mirrors the probe loop:
     * variants of one host:port entry share the window exactly like they
     * share fresh probe results, so lanes the journal knows only through
     * their group's representative still render within the first
     * composition. Only samples measured on the current network are reused. */
    internal fun seedFromJournal(endpoints: List<Endpoint>) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val nowSec = nowEpochSeconds()
        val samplesByEndpoint = healthStore.load()
            .filter { it.networkKey == networkKey }
            .associate { it.endpointId to it.pingSamples }
        if (samplesByEndpoint.isEmpty()) return
        endpoints
            .filter { it.server.isNotBlank() && it.port in 1..65535 }
            .groupBy { it.server.lowercase() + ":" + it.port }
            .forEach { (key, group) ->
                val trimmed = PingWindowPolicy.trimmed(
                    group.flatMap { samplesByEndpoint[it.id].orEmpty() },
                    nowSec,
                )
                if (trimmed.isEmpty()) return@forEach
                windows[key] = trimmed
                val minMs = trimmed.minOf { it.rttMs }.toInt()
                pings = pings + group.associate { it.id to minMs }
            }
    }

    companion object {
        const val DefaultRefreshMs = 30_000L
        const val MaxConcurrentProbes = 6
    }
}
