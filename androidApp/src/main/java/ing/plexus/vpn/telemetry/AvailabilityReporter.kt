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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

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
     *  reporter. Null merely leaves baseline fields absent for non-service
     *  owners such as settings screens. */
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
    private val usageTracker = AvailabilityUsageTracker(nowMs = nowMs) { template, verified, degraded, outage ->
        queue.addHeartbeatDurations(
            template,
            verifiedSeconds = verified,
            degradedSeconds = degraded,
            outageSeconds = outage,
        )
    }
    private val flushMutex = Mutex()
    private val baselineMutex = Mutex()
    @Volatile private var baselineCache: BaselineCache? = null
    @Volatile private var lastFailureAtMs = 0L

    val enabled: Boolean get() = settingsStore.availabilityReportingEnabled()

    /** A user-visible connect episode begins here, not at the terminal failure.
     *  Endpoint attempts inside one orchestration are implementation detail;
     *  the clock treats them as one continuous outage until success or the end
     *  of user intent. Baseline probing is failure-triggered and asynchronous,
     *  so it never blocks or taxes the healthy connect path. */
    fun recordConnectStarted(endpoint: Endpoint) {
        if (!enabled) return
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            usageTracker.end()
            return
        }
        if (!baselineBlocksVpnEvidence(cachedBaselineState())) {
            usageTracker.connectStarted(endpoint.availabilityRoute(), facts.toWire())
        }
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
        if (!enabled) return
        if (!success && failureClass != null && !failureClass.isEndpointHealthRelevant()) {
            usageTracker.end()
            return
        }
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            usageTracker.end()
            return
        }
        val wireNetwork = facts.toWire()
        val route = endpoint.availabilityRoute()
        if (success) {
            usageTracker.connectSucceeded(route, wireNetwork)
        } else {
            usageTracker.connectFailed(continuesConnecting, route, wireNetwork)
        }
        val baseline = cachedBaselineState()
        val eventId = UUID.randomUUID().toString()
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
                    internetState = if (success) null else baseline?.wireValue(),
                ),
            ),
        )
        if (!success) scheduleConnectBaseline(eventId)
    }

    /** One monitor-loop verification tick. Real user traffic proving the tunnel
     *  is the strongest evidence and counted separately from synthetic probe
     *  successes; failures count regardless of which evidence was missing. A
     *  failed tick additionally receives an asynchronous direct-baseline
     *  classification so a dead upstream does not masquerade as VPN downtime. */
    fun recordPassiveVerification(endpoint: Endpoint, outcome: PassiveOutcome) {
        if (!enabled) return
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") {
            usageTracker.end()
            return
        }
        val wireNetwork = facts.toWire()
        val route = endpoint.availabilityRoute()
        val baseline = cachedBaselineState()
        when (outcome) {
            PassiveOutcome.TrafficProven,
            PassiveOutcome.ProbeSucceeded -> usageTracker.passiveVerified(route, wireNetwork)
            PassiveOutcome.Failed -> {
                if (!baselineBlocksVpnEvidence(baseline)) {
                    usageTracker.passiveFailed(route, wireNetwork)
                }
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
        queue.incrementHeartbeat(template, counter)
        if (outcome == PassiveOutcome.Failed) schedulePassiveBaseline(template)
    }

    fun endUsage() {
        usageTracker.end()
    }

    private fun scheduleConnectBaseline(eventId: String) {
        val scope = classificationScope ?: return
        if (baselineProbe == null) return
        scope.launch {
            val state = baselineState()
            queue.updateConnectInternetState(eventId, state.wireValue())
            applyBaselineToUsageClock(state)
        }
    }

    private fun schedulePassiveBaseline(template: AvailabilityEvent) {
        val scope = classificationScope ?: return
        if (baselineProbe == null) return
        scope.launch {
            val state = baselineState()
            when (state) {
                InternetBaselineState.None ->
                    queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedNoInternet)
                InternetBaselineState.Unknown ->
                    queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedInternetUnknown)
                InternetBaselineState.Global,
                InternetBaselineState.RuOnly -> Unit
            }
            applyBaselineToUsageClock(state)
        }
    }

    private fun applyBaselineToUsageClock(state: InternetBaselineState?) {
        if (baselineBlocksVpnEvidence(state)) usageTracker.internetUnavailable()
    }

    private fun baselineBlocksVpnEvidence(state: InternetBaselineState?): Boolean =
        state == InternetBaselineState.None || state == InternetBaselineState.Unknown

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
            val state = withContext(Dispatchers.IO) {
                runCatching { probe() }.getOrDefault(InternetBaselineState.Unknown)
            }
            baselineCache = BaselineCache(networkKey, state, nowMs())
            state
        }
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
        usageTracker.end()
        queue.clear()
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
            val pending = queue.pending()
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
    }
}
