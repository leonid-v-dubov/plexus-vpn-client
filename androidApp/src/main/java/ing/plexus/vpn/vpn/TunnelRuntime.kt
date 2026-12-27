package ing.plexus.vpn.vpn

import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.SplitTunnelMode

/** In-process Android tunnel handoff. This is the deliberate Android
 * non-uniformity from the module architecture: unlike Windows, the privileged
 * tunnel host is the app's own foreground VpnService process. Endpoint material
 * stays memory-only in this handoff and is never logged. */
object TunnelRuntime {
    @Volatile var pendingStart: PendingTunnelStart? = null

    /** The request currently owned by the service. MainActivity rewrites it
     * through pendingStart when split-tunnel routing changes so the service's
     * debounced rebuild does not reuse stale domain atoms. */
    @Volatile var activeStart: PendingTunnelStart? = null
}

data class PendingTunnelStart(
    val preferredEndpointId: String,
    val endpoints: List<Endpoint>,
    val bypassDomains: List<String> = emptyList(),
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Exclude,
)

data class TunnelSessionStatsBaseline(
    val startedAtElapsedRealtimeSeconds: Long,
    val metricsPort: Int? = null,
    val sessionSequence: Long = 0L,
)

object TunnelStateBus {
    @Volatile var listener: ((ConnectionSnapshot) -> Unit)? = null
    @Volatile var sessionStatsListener: ((TunnelSessionStatsBaseline?) -> Unit)? = null
    @Volatile var lastSnapshot: ConnectionSnapshot? = null
    @Volatile var sessionStatsBaseline: TunnelSessionStatsBaseline? = null
    @Volatile var hardLockdownEnabled: Boolean? = null
    @Volatile var alwaysOnEnabled: Boolean? = null
    @Volatile var explicitThroughputMeasurementActive: Boolean = false
    /** Latest end-to-end latency measured by the monitor's quality probe
     *  through the live tunnel — null when no tunnel carries traffic or no
     *  probe completed yet. Publication-only state: it never influences
     *  phase transitions, it exists so presentation can show the honest
     *  experienced latency beside the entry-only picker pings. */
    @Volatile var verificationLatencyMs: Long? = null
    @Volatile var verificationLatencyListener: ((Long?) -> Unit)? = null
    private val sessionStatsSequence = java.util.concurrent.atomic.AtomicLong()

    fun publishVerificationLatency(latencyMs: Long?) {
        verificationLatencyMs = latencyMs
        verificationLatencyListener?.invoke(latencyMs)
    }

    fun publish(snapshot: ConnectionSnapshot) {
        lastSnapshot = snapshot
        listener?.invoke(snapshot)
    }

    fun publishSessionStatsBaseline(baseline: TunnelSessionStatsBaseline?) {
        val published = baseline?.copy(sessionSequence = sessionStatsSequence.incrementAndGet())
        sessionStatsBaseline = published
        sessionStatsListener?.invoke(published)
    }
}

object TunnelErrorCodes {
    const val VpnConsentDenied = "vpn-consent-denied"
    const val NoEndpoints = "no-endpoints"
    const val EndpointConfigInvalid = "endpoint-config-invalid"
    const val MissingClientConfig = "missing-client-config"
    const val VpnEstablishFailed = "vpn-establish-failed"
    const val EngineStartFailed = "engine-start-failed"
    const val TrafficCheckFailed = "traffic-check-failed"
    const val ConnectFailed = "connect-failed"
    const val Unexpected = "unexpected"
}
