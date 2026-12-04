package ing.plexus.vpn.vpn

import ing.plexus.vpn.core.control.ConnectionSnapshot

/** In-process Android tunnel handoff. This is the deliberate Android
 * non-uniformity from the module architecture: unlike Windows, the privileged
 * tunnel host is the app's own foreground VpnService process. The config is
 * memory-only credential material and is never logged. */
object TunnelRuntime {
    @Volatile var pendingStart: PendingTunnelStart? = null
}

data class PendingTunnelStart(
    val endpointId: String,
    val clientConfigJson: String,
)

object TunnelStateBus {
    @Volatile var listener: ((ConnectionSnapshot) -> Unit)? = null
    @Volatile var lastSnapshot: ConnectionSnapshot? = null
    @Volatile var hardLockdownEnabled: Boolean? = null

    fun publish(snapshot: ConnectionSnapshot) {
        lastSnapshot = snapshot
        listener?.invoke(snapshot)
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
    const val Unexpected = "unexpected"
}
