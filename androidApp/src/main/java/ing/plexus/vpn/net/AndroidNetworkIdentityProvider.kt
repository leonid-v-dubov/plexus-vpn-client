package ing.plexus.vpn.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import java.security.MessageDigest

/** Coarse local network identity for per-network endpoint health. SSIDs are
 * never stored or logged; when Android exposes one, only a truncated SHA-256
 * digest is used. Without the SSID the key intentionally degrades to wifi/cellular. */
class AndroidNetworkIdentityProvider(context: Context) {
    private val appContext = context.applicationContext

    fun currentNetworkKey(): String {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        return when (val effective = effectivePhysicalCapabilities(connectivity)) {
            null -> "offline"
            else -> when {
                effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi:" + wifiSsidHash() + countrySuffix()
                effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> cellularNetworkKey()
                effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet" + countrySuffix()
                else -> "other" + countrySuffix()
            }
        }
    }

    /** Direct baseline probes are allowed only when the default route is not a VPN
     *  and the physical network is not roaming. Wi-Fi and wired networks count as
     *  non-roaming; cellular requires the platform NOT_ROAMING capability. */
    fun currentNetworkAllowsProviderBaseline(): Boolean {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities) ?: return false
        if (active.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return when (val effective = effectivePhysicalCapabilities(connectivity)) {
            null -> false
            else -> when {
                effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> true
                effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                else -> false
            }
        }
    }

    /** Roaming state of the underlying physical network. Unlike the direct-probe
     *  gate, this remains meaningful while our own VPN is the active network. */
    fun currentPhysicalNetworkIsNonRoaming(): Boolean {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return when (val effective = effectivePhysicalCapabilities(connectivity)) {
            null -> false
            else -> when {
                effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> true
                effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                else -> false
            }
        }
    }

    /** Cellular health memory is scoped by the registered network country and
     *  operator. A user who crosses a border gets a fresh direct-first attempt;
     *  stable direct failure in the previous country does not leak into the new
     *  one. Operator ids are hashed because they are only equality input. */
    private fun cellularNetworkKey(): String {
        val telephony = appContext.getSystemService(TelephonyManager::class.java)
        val operator = telephony?.networkOperator
            ?.takeIf { it.isNotBlank() }
            ?.let(::shortHash)
            ?: "unknown"
        return "cellular:$operator" + countrySuffix()
    }

    /** The registered network country is a coarse location hint. The SIM issuer
     * country is deliberately not a fallback: a Russian SIM remains Russian while
     * its owner roams, and using it would pin foreign travel to Russian failure
     * memory. Unknown is better than a wrong country. */
    private fun countrySuffix(): String {
        val country = appContext.getSystemService(TelephonyManager::class.java)
            ?.networkCountryIso
            ?.lowercase()
            ?.takeIf { it.length == 2 }
            ?: return ""
        return ";cc=$country"
    }

    /** Coarse network cohort for opted-in availability reports. The operator
     * PLMN is the only non-aggregated value and it is not sensitive — it names
     * the carrier, never the subscriber; the server reduces it to the carrier
     * group and discards it. SSIDs never participate: there is no Wi-Fi cohort
     * finer than "home network" anywhere in the report. */
    data class NetworkFacts(
        val type: String,
        val country: String?,
        val operatorMccMnc: String?,
        val roaming: Boolean?,
        val validated: Boolean,
    )

    /** Current physical-network facts, readable while our own VPN is the active
     * network because transport/wifi/cellular capabilities live on the
     * underlying networks. No dangerous permission is required: the operator
     * PLMN and network country ride the registered network, not the SIM. */
    fun currentNetworkFacts(): NetworkFacts {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return NetworkFacts("unknown", null, null, null, validated = false)
        val effective = effectivePhysicalCapabilities(connectivity)
            ?: return NetworkFacts("offline", networkCountry(), null, null, validated = false)
        val validated = effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return when {
            effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                NetworkFacts("wifi", networkCountry(), null, roaming = false, validated = validated)
            effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val telephony = appContext.getSystemService(TelephonyManager::class.java)
                val plmn = telephony?.networkOperator?.takeIf { it.length in 5..6 }
                NetworkFacts(
                    "cellular",
                    networkCountry(),
                    plmn,
                    roaming = !effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
                    validated = validated,
                )
            }
            effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                NetworkFacts("ethernet", networkCountry(), null, roaming = false, validated = validated)
            else -> NetworkFacts("other", networkCountry(), null, null, validated = validated)
        }
    }

    private fun networkCountry(): String? =
        appContext.getSystemService(TelephonyManager::class.java)
            ?.networkCountryIso
            ?.lowercase()
            ?.takeIf { it.length == 2 }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun effectivePhysicalCapabilities(connectivity: ConnectivityManager): NetworkCapabilities? {
        val capabilities = connectivity.allNetworks
            .asSequence()
            .mapNotNull { network -> connectivity.getNetworkCapabilities(network) }
            .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            .toList()
        val active = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        return capabilities.firstOrNull {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } ?: capabilities.firstOrNull {
            it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } ?: active?.takeUnless { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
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
