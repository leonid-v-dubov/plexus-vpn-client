package ing.plexus.vpn.telemetry

import android.content.Context
import android.util.Log
import ing.plexus.vpn.auth.EncryptedAuthStore
import ing.plexus.vpn.auth.VpnAuthClient
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.control.isEndpointHealthRelevant
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.settings.VpnSettingsStore
import kotlinx.coroutines.Dispatchers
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
) {
    private val appContext = context.applicationContext
    private val queue = AvailabilityQueue(appContext)
    private val flushMutex = Mutex()
    @Volatile private var lastFailureAtMs = 0L

    val enabled: Boolean get() = settingsStore.availabilityReportingEnabled()

    /** One finished connect attempt — success meaning full tunnel verification,
     *  never just a TCP open. User-cancelled attempts and local interface
     *  problems are device noise, not network blocking evidence, and ephemeral
     *  measurement tunnels are excluded by the caller contract: the matrix
     *  answers "does the VPN connect for users", not "do speedtests probe". */
    fun recordConnect(endpoint: Endpoint, success: Boolean, failureClass: ConnectFailureClass?, latencyMs: Long?) {
        if (!enabled) return
        if (!success && failureClass != null && !failureClass.isEndpointHealthRelevant()) return
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") return
        queue.append(
            AvailabilityEvent(
                id = UUID.randomUUID().toString(),
                kind = AvailabilityEvent.KindConnect,
                measuredAt = measurementMinute(),
                network = facts.toWire(),
                route = endpoint.availabilityRoute(),
                connect = AvailabilityConnect(
                    success = success,
                    failureClass = if (success) null else failureClass?.name,
                    latencyMs = latencyMs?.coerceIn(0, 120_000),
                ),
            ),
        )
    }

    /** One monitor-loop verification tick. Real user traffic proving the tunnel
     *  is the strongest evidence and counted separately from synthetic probe
     *  successes; failures count regardless of which evidence was missing. */
    fun recordPassiveVerification(endpoint: Endpoint, outcome: PassiveOutcome) {
        if (!enabled) return
        val facts = networkIdentityProvider.currentNetworkFacts()
        if (facts.type == "offline") return
        val template = AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            kind = AvailabilityEvent.KindHeartbeat,
            measuredAt = bucketMinute(),
            network = facts.toWire(),
            route = endpoint.availabilityRoute(),
        )
        val counter = when (outcome) {
            PassiveOutcome.TrafficProven -> AvailabilityQueue.HeartbeatCounter.TrafficProven
            PassiveOutcome.ProbeSucceeded -> AvailabilityQueue.HeartbeatCounter.VerifyOk
            PassiveOutcome.Failed -> AvailabilityQueue.HeartbeatCounter.VerifyFailed
        }
        queue.incrementHeartbeat(template, counter)
    }

    enum class PassiveOutcome {
        TrafficProven,
        ProbeSucceeded,
        Failed,
    }

    fun pendingCount(): Int = queue.pending().size

    fun clearAll() {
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
        private const val SchemaVersion = 1
        private const val MaxBatchEvents = 150
        private const val HeartbeatBucketMs = 15 * 60 * 1000L
        private const val FailureBackoffMs = 90_000L
        private const val UnauthorizedExtraBackoffMs = 30 * 60 * 1000L
    }
}
