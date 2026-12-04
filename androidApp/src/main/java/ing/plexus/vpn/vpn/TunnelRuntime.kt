package ing.plexus.vpn.vpn

import ing.plexus.vpn.core.control.ConnectionSnapshot

/** In-process Android tunnel handoff. This is the deliberate Android
 * non-uniformity from the module architecture: unlike Windows, the privileged
 * tunnel host is the app's own foreground VpnService process. */
object TunnelRuntime {
    @Volatile var pendingClientConfigJson: String? = null
}

object TunnelStateBus {
    @Volatile var listener: ((ConnectionSnapshot) -> Unit)? = null

    fun publish(snapshot: ConnectionSnapshot) {
        listener?.invoke(snapshot)
    }
}
