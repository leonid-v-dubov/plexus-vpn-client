package ing.plexus.vpn.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** The physical network control-plane traffic must ride when it has to stay
 *  independent of the tunnel's own state: the first WIFI/CELLULAR network
 *  that is not a VPN. Null means no physical path exists — tunnel-independent
 *  work is impossible and callers either refuse or fall back to the
 *  process-default route. */
object PhysicalNetwork {
    fun resolve(context: Context): Network? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val physical = connectivity.allNetworks.filter { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@filter false
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    )
        }
        return physical.firstOrNull { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: physical.firstOrNull()
    }
}
