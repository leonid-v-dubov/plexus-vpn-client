package ing.plexus.vpn.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.security.MessageDigest

/** Coarse local network identity for per-network endpoint health. SSIDs are
 * never stored or logged; when Android exposes one, only a truncated SHA-256
 * digest is used. Without the SSID the key intentionally degrades to wifi/cellular. */
class AndroidNetworkIdentityProvider(context: Context) {
    private val appContext = context.applicationContext

    fun currentNetworkKey(): String {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val capabilities = connectivity.allNetworks
            .asSequence()
            .mapNotNull { network -> connectivity.getNetworkCapabilities(network) }
            .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            .toList()
        val active = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        val effective = capabilities.firstOrNull {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } ?: capabilities.firstOrNull {
            it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } ?: active?.takeUnless { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
        return when {
            effective == null -> "offline"
            effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi:" + wifiSsidHash()
            effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }

    private fun wifiSsidHash(): String {
        val wifi = appContext.getSystemService(WifiManager::class.java) ?: return "unknown"
        val ssid = runCatching { wifi.connectionInfo?.ssid }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
            ?.removeSurrounding("\"")
            ?: return "unknown"
        val digest = MessageDigest.getInstance("SHA-256").digest(ssid.encodeToByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
