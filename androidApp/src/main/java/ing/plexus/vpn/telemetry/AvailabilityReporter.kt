package ing.plexus.vpn.telemetry

import android.content.Context
import android.util.Log
import ing.plexus.vpn.auth.EncryptedAuthStore
import ing.plexus.vpn.auth.VpnAuthClient
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.control.isEndpointHealthRelevant
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.net.InternetBaselineState
import ing.plexus.vpn.settings.VpnSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Opt-in availability reporting brain. Recording is a no-op unless the user
 * explicitly enabled availability statistics; everything recorded is coarse
 * cohort evidence — the account, the device, endpoint addresses and network
 * names never enter the queue. Uploads are batched and honest about delivery:
 * a measurement taken while the API is unreachable stays queued with its
 * original minute-precision timestamp, and the delivery counters travelling
 * with it tell the server how often internet existed but our host did not
 * answer.
 */
class AvailabilityReporter(
    context: Context,
    private val settingsStore: VpnSettingsStore,
    private val networkIdentityProvider: AndroidNetworkIdentityProvider,
    /** Blocking direct-baseline probe, always invoked on Dispatchers.IO by the
     *  reporter. Flush-only owners such as settings screens may pass null;
     *  service-owned failure measurements then remain conservatively unknown. */
    private val baselineProbe: (() -> InternetBaselineState)? = null,
    private val classificationScope: CoroutineScope? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class BaselineCache(
        val networkKey: String,
        val state: InternetBaselineState,
        val measuredAtMs: Long,
    )

    private val appContext = context.applicationContext
    private val queue = AvailabilityQueue(appContext)
    private val usageTracker = AvailabilityUsageTracker(
        nowMs = nowMs,
        consentGeneration = { queueGeneration.get() },
    ) { template, verified, degraded, outage ->
        // The toggle race matters: a revocation running concurrently with a
        // monitor transition must not let the transition write one last row
        // after the queue was cleared. The settings read is deliberately the
        // live store, not the enabled snapshot taken when the transition began.
        synchronized(consentWriteLock) {
            if (enabled) {
                queue.addHeartbeatDurations(
                    template,
                    verifiedSeconds = verified,
                    degradedSeconds = degraded,
                    outageSeconds = outage,
                )
            }
        }
    }
    private val baselineMutex = Mutex()
    @Volatile private var baselineCache: BaselineCache? = null

    val enabled: Boolean get() = settingsStore.availabilityReportingEnabled()

    /** A user-visible connect episode begins here, not at the terminal failure.
     *  Endpoint attempts inside one orchestration are implementation detail;
     *  the clock treats them as one continuous outage until success or the end
     *  of user intent. Baseline probing is failure-triggered and asynchronous,
     *  so it never blocks or taxes the healthy connect path. */
    fun recordConnectStarted(endpoint: Endpoint) {
        if (!enabled) {
            usageTracker.reset()
            return
        }
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            discardUsageEvidence()
            usageTracker.end()
            return
        }
        usageTracker.connectStarted(endpoint.availabilityRoute(), facts.toWire())
        applyBaselineToUsageClock(cachedBaselineState())
    }

    /** One finished connect attempt — success meaning full tunnel verification,
     *  never just a TCP open. User-cancelled attempts and local interface
     *  problems are device noise, not network blocking evidence, and ephemeral
     *  measurement tunnels are excluded by the caller contract: the matrix
     *  answers "does the VPN connect for users", not "do speedtests probe". */
    fun recordConnect(
        endpoint: Endpoint,
        success: Boolean,
        failureClass: ConnectFailureClass?,
        latencyMs: Long?,
        continuesConnecting: Boolean = false,
    ) {
        if (!enabled) {
            usageTracker.reset()
            return
        }
        val consentGeneration = queueGeneration.get()
        if (!success && failureClass != null && !failureClass.isEndpointHealthRelevant()) {
            discardUsageEvidence()
            usageTracker.end()
            return
        }
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            discardUsageEvidence()
            usageTracker.end()
            return
        }
        val wireNetwork = facts.toWire()
        val route = endpoint.availabilityRoute()
        val baseline = cachedBaselineState()
        val trackBaseline = !success && classificationScope != null && baselineProbe != null
        if (success) {
            usageTracker.connectSucceeded(route, wireNetwork)
            resolvePendingUsageAfterPositiveEvidence(baseline)
        } else {
            usageTracker.connectFailed(continuesConnecting, route, wireNetwork)
            applyBaselineToUsageClock(baseline)
            if (baseline == null && !trackBaseline) usageTracker.internetUnavailable()
        }
        val eventId = UUID.randomUUID().toString()
        if (trackBaseline) pendingConnectBaselines.add(eventId)
        val appended = try {
            consentWrite(consentGeneration) {
                queue.append(
                    AvailabilityEvent(
                        id = eventId,
                        kind = AvailabilityEvent.KindConnect,
                        measuredAt = measurementMinute(),
                        network = wireNetwork,
                        route = route,
                        connect = AvailabilityConnect(
                            success = success,
                            failureClass = if (success) null else failureClass?.name,
                            latencyMs = latencyMs?.coerceIn(0, 120_000),
                            // Unknown is the safe initial state, not a missing value:
                            // legacy null means positive VPN evidence for v1
                            // compatibility, while a v2 failure whose baseline probe
                            // has not finished must not accuse the VPN yet.
                            internetState = if (success) null else (baseline ?: InternetBaselineState.Unknown).wireValue(),
                        ),
                    ),
                )
            }
        } catch (error: Throwable) {
            if (trackBaseline) pendingConnectBaselines.remove(eventId)
            throw error
        }
        if (!appended) {
            if (trackBaseline) pendingConnectBaselines.remove(eventId)
            return
        }
        if (!success) scheduleConnectBaseline(eventId, consentGeneration)
    }

    /** One monitor-loop verification tick. Real user traffic proving the tunnel
     *  is the strongest evidence and counted separately from synthetic probe
     *  successes; failures count regardless of which evidence was missing. A
     *  failed tick additionally receives an asynchronous direct-baseline
     *  classification so a dead upstream does not masquerade as VPN downtime. */
    fun recordPassiveVerification(endpoint: Endpoint, outcome: PassiveOutcome) {
        if (!enabled) {
            usageTracker.reset()
            return
        }
        val consentGeneration = queueGeneration.get()
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            discardUsageEvidence()
            usageTracker.end()
            return
        }
        val wireNetwork = facts.toWire()
        val route = endpoint.availabilityRoute()
        val baseline = cachedBaselineState()
        val trackBaseline = outcome == PassiveOutcome.Failed && classificationScope != null && baselineProbe != null
        when (outcome) {
            PassiveOutcome.TrafficProven,
            PassiveOutcome.ProbeSucceeded -> {
                usageTracker.passiveVerified(route, wireNetwork)
                resolvePendingUsageAfterPositiveEvidence(baseline)
            }
            PassiveOutcome.Failed -> {
                usageTracker.passiveFailed(route, wireNetwork)
                applyBaselineToUsageClock(baseline)
                if (baseline == null && !trackBaseline) usageTracker.internetUnavailable()
            }
        }
        val template = AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            kind = AvailabilityEvent.KindHeartbeat,
            measuredAt = bucketMinute(),
            network = wireNetwork,
            route = route,
        )
        val counter = when (outcome) {
            PassiveOutcome.TrafficProven -> AvailabilityQueue.HeartbeatCounter.TrafficProven
            PassiveOutcome.ProbeSucceeded -> AvailabilityQueue.HeartbeatCounter.VerifyOk
            PassiveOutcome.Failed -> AvailabilityQueue.HeartbeatCounter.VerifyFailed
        }
        if (trackBaseline) {
            // Reserve the classification before the row exists in the durable
            // queue: a flush already running on another component must observe
            // the in-flight classification before snapshotting the bucket.
            pendingPassiveBaselineClassifications.incrementAndGet()
        }
        val written = try {
            consentWrite(consentGeneration) {
                queue.incrementHeartbeat(template, counter)
            }
        } catch (error: Throwable) {
            if (trackBaseline) pendingPassiveBaselineClassifications.decrementAndGet()
            throw error
        }
        if (!written) {
            if (trackBaseline) pendingPassiveBaselineClassifications.decrementAndGet()
            return
        }
        if (outcome == PassiveOutcome.Failed) {
            if (trackBaseline) {
                schedulePassiveBaseline(template, consentGeneration)
            } else {
                // Without a service-owned classifier the conservative wire
                // state is unknown, not positive VPN evidence.
                consentWrite(consentGeneration) {
                    queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedInternetUnknown)
                }
                usageTracker.internetUnavailable()
            }
        }
    }

    fun endUsage() {
        if (enabled) {
            usageTracker.end()
        } else {
            usageTracker.reset()
        }
    }

    private fun scheduleConnectBaseline(eventId: String, generation: Int) {
        val scope = classificationScope ?: return
        if (baselineProbe == null) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // Even a cancelled/failed classifier must settle the conservative
                // unknown path; otherwise passive evidence could accidentally
                // remain positive and buffered usage time would never resolve.
                val state = runCatching { baselineState() }.getOrDefault(InternetBaselineState.Unknown)
                val writeAllowed = consentWrite(generation) {
                    queue.updateConnectInternetState(eventId, state.wireValue())
                }
                if (writeAllowed) applyBaselineToUsageClock(state)
            } finally {
                pendingConnectBaselines.remove(eventId)
            }
        }
        // LAZY start makes the accounting exact: start() returns true when the
        // body was handed to the scope even if it completes immediately, while
        // false means a cancelled scope will never run the finally block.
        if (!job.start()) {
            // The row was born as unknown; a classifier that never starts must
            // also make the buffered usage time conservatively non-evidence.
            usageTracker.internetUnavailable()
            pendingConnectBaselines.remove(eventId)
        }
    }

    private fun schedulePassiveBaseline(template: AvailabilityEvent, generation: Int) {
        val scope = classificationScope ?: return
        if (baselineProbe == null) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // Same conservative settlement as connect classification.
                val state = runCatching { baselineState() }.getOrDefault(InternetBaselineState.Unknown)
                val writeAllowed = consentWrite(generation) {
                    when (state) {
                        InternetBaselineState.None ->
                            queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedNoInternet)
                        InternetBaselineState.Unknown ->
                            queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedInternetUnknown)
                        InternetBaselineState.Global,
                        InternetBaselineState.RuOnly -> Unit
                    }
                }
                if (writeAllowed) applyBaselineToUsageClock(state)
            } finally {
                pendingPassiveBaselineClassifications.decrementAndGet()
            }
        }
        // LAZY start makes the accounting exact: start() returns true when the
        // body was handed to the scope even if it completes immediately, while
        // false means a cancelled scope will never run the finally block.
        if (!job.start()) {
            consentWrite(generation) {
                queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedInternetUnknown)
            }
            usageTracker.internetUnavailable()
            pendingPassiveBaselineClassifications.decrementAndGet()
        }
    }

    private fun applyBaselineToUsageClock(state: InternetBaselineState?) {
        when (state) {
            InternetBaselineState.Global,
            InternetBaselineState.RuOnly -> usageTracker.internetEvidenceAvailable()
            InternetBaselineState.None,
            InternetBaselineState.Unknown -> usageTracker.internetUnavailable()
            null -> Unit
        }
    }

    /** A transition back to verified time does not by itself prove what the
     *  direct baseline was during the preceding negative interval. Publish the
     *  buffered interval only with a positive baseline classification; keep it
     *  memory-only while a failure-triggered probe is still in flight and drop
     *  it conservatively when no classifier will ever answer. */
    private fun resolvePendingUsageAfterPositiveEvidence(state: InternetBaselineState?) {
        when {
            state == InternetBaselineState.Global || state == InternetBaselineState.RuOnly ->
                usageTracker.internetEvidenceAvailable()
            state == InternetBaselineState.None || state == InternetBaselineState.Unknown ->
                usageTracker.internetUnavailable()
            pendingConnectBaselines.isEmpty() && pendingPassiveBaselineClassifications.get() == 0 ->
                usageTracker.internetUnavailable()
            else -> Unit
        }
    }

    private fun discardUsageEvidence() {
        usageTracker.internetUnavailable()
    }

    /** Serialize every fresh measurement write with consent revocation. Either
     *  the write wins and clearAll removes it, or revocation wins and the
     *  generation/enabled check prevents a post-clear resurrection. */
    private fun consentWrite(generation: Int, write: () -> Unit): Boolean =
        synchronized(consentWriteLock) {
            if (!enabled || generation != queueGeneration.get()) {
                false
            } else {
                write()
                true
            }
        }

    /** Cached per network attachment so a failover burst costs at most one
     *  control round. Two minutes is deliberately short: upstream connectivity
     *  can return without Android changing the network key. */
    private suspend fun baselineState(): InternetBaselineState {
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") return InternetBaselineState.None
        val probe = baselineProbe ?: return InternetBaselineState.Unknown
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val now = nowMs()
        cachedBaseline(networkKey, now)?.let { return it }
        return baselineMutex.withLock {
            cachedBaseline(networkKey, nowMs())?.let { return@withLock it }
            val state = withTimeoutOrNull(BaselineProbeHardTimeoutMs) {
                withContext(Dispatchers.IO) {
                    runCatching { probe() }.getOrDefault(InternetBaselineState.Unknown)
                }
            } ?: InternetBaselineState.Unknown
            baselineCache = BaselineCache(networkKey, state, nowMs())
            state
        }
    }

    /** Reuses a baseline round already performed by the service for quality
     *  attribution. This is cache population only — no measurement shape or
     *  wire payload changes — and prevents an opted-in failure report from
     *  immediately repeating the same physical-network control probes. */
    fun seedBaselineState(state: InternetBaselineState, networkKey: String) {
        baselineCache = BaselineCache(networkKey, state, nowMs())
    }

    private fun cachedBaselineState(): InternetBaselineState? =
        cachedBaseline(networkIdentityProvider.currentNetworkKey(), nowMs())

    private fun cachedBaseline(networkKey: String, now: Long): InternetBaselineState? {
        val cached = baselineCache ?: return null
        if (cached.networkKey != networkKey) return null
        if (now - cached.measuredAtMs > BaselineCacheMs) return null
        return cached.state
    }

    private fun InternetBaselineState.wireValue(): String = when (this) {
        InternetBaselineState.Global -> "global"
        InternetBaselineState.RuOnly -> "ru-only"
        InternetBaselineState.None -> "none"
        InternetBaselineState.Unknown -> "unknown"
    }

    enum class PassiveOutcome {
        TrafficProven,
        ProbeSucceeded,
        Failed,
    }

    fun pendingCount(): Int = queue.pending().size

    fun clearAll() {
        usageTracker.reset()
        synchronized(consentWriteLock) {
            queueGeneration.incrementAndGet()
            queue.clear()
        }
    }

    /** Uploads the oldest pending batch when the user is signed in and the
     *  failure backoff allows it. Returns true when a batch was accepted.
     *  Everything about the failure path is deliberate: unreachable API with
     *  otherwise-validated internet is exactly the evidence shape the user
     *  asked to keep honest, so the attempt is recorded onto the events. */
    suspend fun flush(appVersion: String): Boolean = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext false
        if (!flushMutex.tryLock()) return@withContext false
        try {
            val now = System.currentTimeMillis()
            if (now - lastFailureAtMs < FailureBackoffMs) return@withContext false
            awaitBaselineClassifications()
            val pending = queue.pending().filterNot { pendingConnectBaselines.contains(it.id) }
            if (pending.isEmpty()) return@withContext false
            val authClient = VpnAuthClient(EncryptedAuthStore(appContext))
            if (!authClient.signedIn) return@withContext false
            val batch = pending.take(MaxBatchEvents)
            val payload = AvailabilityWire.encodeBatch(SchemaVersion, appVersion, batch)
            val result = authClient.uploadAvailabilityReports(payload)
            val ids = batch.map { it.id }.toSet()
            when (result) {
                VpnAuthClient.AvailabilityUploadResult.Success -> {
                    queue.markUploaded(ids)
                    lastFailureAtMs = 0L
                    return@withContext true
                }
                VpnAuthClient.AvailabilityUploadResult.Unauthorized -> {
                    // A dead session cannot deliver anything; the events age out
                    // of the bounded queue instead of retrying forever. Backing
                    // off hard keeps a signed-out client from hammering the API.
                    lastFailureAtMs = now + UnauthorizedExtraBackoffMs
                    queue.markUploadFailed(ids, onlineValidated = false)
                    return@withContext false
                }
                VpnAuthClient.AvailabilityUploadResult.Unreachable -> {
                    // No answer at all with otherwise-validated internet is exactly
                    // the censorship evidence shape the user asked to keep honest.
                    // HTTP rejections prove reachability and must never wear it.
                    val online = networkIdentityProvider.currentNetworkFacts().validated
                    queue.markUploadFailed(ids, onlineValidated = online)
                    lastFailureAtMs = now
                    return@withContext false
                }
                else -> {
                    queue.markUploadFailed(ids, onlineValidated = false)
                    lastFailureAtMs = now
                    return@withContext false
                }
            }
        } catch (error: Throwable) {
            Log.w(LogTag, "availability flush failed: ${error.javaClass.simpleName}")
            lastFailureAtMs = System.currentTimeMillis()
            return@withContext false
        } finally {
            flushMutex.unlock()
        }
    }

    /** Late baseline classification must not lose the upload race. Connect
     *  failures carry their state on one immutable row, while passive failures
     *  backfill an additive subset counter into their heartbeat bucket; both
     *  shapes therefore wait for the bounded probe round. The coordination
     *  state is process-wide because the queue itself is process-wide and the
     *  UI owner of a best-effort flush is a different reporter instance than
     *  the VPN service owner of measurements. */
    private suspend fun awaitBaselineClassifications() {
        val deadline = System.currentTimeMillis() + BaselinePublishGraceMs
        while ((pendingConnectBaselines.isNotEmpty() || pendingPassiveBaselineClassifications.get() > 0) &&
            System.currentTimeMillis() < deadline) {
            delay(200)
        }
    }

    private fun AndroidNetworkIdentityProvider.NetworkFacts.toWire(): AvailabilityNetwork =
        AvailabilityNetwork(type = type, country = country, operatorMccMnc = operatorMccMnc, roaming = roaming)

    private fun measurementMinute(): String =
        Instant.ofEpochMilli(System.currentTimeMillis()).truncatedTo(ChronoUnit.MINUTES).toString()

    /** Heartbeat buckets align to wall-clock 15-minute boundaries so counters
     *  across devices land in the same windows. */
    private fun bucketMinute(): String {
        val bucketMs = System.currentTimeMillis() / HeartbeatBucketMs * HeartbeatBucketMs
        return Instant.ofEpochMilli(bucketMs).truncatedTo(ChronoUnit.MINUTES).toString()
    }

    companion object {
        private const val LogTag = "AvailabilityReporter"
        private const val SchemaVersion = 2
        private const val MaxBatchEvents = 150
        private const val HeartbeatBucketMs = 15 * 60 * 1000L
        private const val FailureBackoffMs = 90_000L
        private const val UnauthorizedExtraBackoffMs = 30 * 60 * 1000L
        private const val BaselineCacheMs = 2 * 60 * 1000L
        private const val BaselineProbeHardTimeoutMs = 15_000L
        private const val BaselinePublishGraceMs = 16_000L

        /** Queue-wide upload coordination. Reporter instances are lightweight
         *  owners in different Android components, but they share one durable
         *  queue inside one process; making these locks instance-local would
         *  let a UI-triggered flush overtake the service's still-running
         *  baseline classification. */
        private val flushMutex = Mutex()
        private val pendingConnectBaselines = ConcurrentHashMap.newKeySet<String>()
        private val pendingPassiveBaselineClassifications = AtomicInteger(0)
        private val queueGeneration = AtomicInteger(0)
        private val consentWriteLock = Any()
        @Volatile private var lastFailureAtMs = 0L
    }
}
