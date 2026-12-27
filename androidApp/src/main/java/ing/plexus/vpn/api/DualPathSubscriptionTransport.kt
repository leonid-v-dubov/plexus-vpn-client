package ing.plexus.vpn.api

import android.net.Network
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult

/** Subscription fetch transport that does not depend on the tunnel's own
 *  state. The process-default route is wrong for control-plane traffic in
 *  two ways: while the tunnel is establishing (or flapping through a
 *  reconnect) its interface already captures the app's traffic, so a fetch
 *  started or in flight at that moment blackholes even though the physical
 *  network is healthy — and when the tunnel is up but dead, a tunnel-riding
 *  refresh can never deliver the very subscription that would heal it.
 *
 *  Both candidate paths are therefore tried in order: when the tunnel is
 *  connected the default route goes first (the fetch stays hidden inside
 *  the tunnel), otherwise the physical network goes first because the
 *  tunnel path cannot carry anything yet. Only network-class and TLS
 *  failures fall through to the other path — a definitive HTTP answer or an
 *  invalid URL is the server's truth on either path and must not be
 *  retried. */
class DualPathSubscriptionTransport(
    private val physicalNetwork: () -> Network?,
    private val tunnelConnected: () -> Boolean,
) : SubscriptionTransport {
    override fun GET(url: String, accept: String): SubscriptionTransportResult {
        val viaPhysical = physicalNetwork()?.let { network ->
            AndroidSubscriptionTransport { target -> network.openConnection(target) }
        }
        return fetchOrdered(viaPhysical, AndroidSubscriptionTransport(), tunnelConnected(), url, accept)
    }

    companion object {
        /** The fallback policy, separated from the android.net.Network edge
         *  so unit tests can exercise it with fake transports. */
        internal fun fetchOrdered(
            viaPhysical: SubscriptionTransport?,
            viaDefault: SubscriptionTransport,
            tunnelConnected: Boolean,
            url: String,
            accept: String,
        ): SubscriptionTransportResult {
            val order = if (tunnelConnected) {
                listOfNotNull(viaDefault, viaPhysical)
            } else {
                listOfNotNull(viaPhysical, viaDefault)
            }
            var lastFailure: SubscriptionTransportResult.Failure? = null
            for (transport in order.distinct()) {
                when (val result = transport.GET(url, accept)) {
                    is SubscriptionTransportResult.Success -> return result
                    is SubscriptionTransportResult.Failure -> {
                        if (result.kind != SubscriptionTransportFailureKind.Network &&
                            result.kind != SubscriptionTransportFailureKind.Tls
                        ) {
                            return result
                        }
                        lastFailure = result
                    }
                }
            }
            return lastFailure ?: SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        }
    }
}
