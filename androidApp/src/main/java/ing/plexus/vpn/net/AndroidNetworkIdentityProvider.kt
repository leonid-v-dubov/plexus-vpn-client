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
    private val dataSubscriptionTelephony = DataSubscriptionTelephony.forContext(appContext)

    /** True when no usable physical network exists at all — the same predicate
     * that produces the `offline` network key and facts. A present-but-
     * unvalidated network is the normal censorship contour and answers false:
     * only total absence makes a connect sweep certainly futile. */
    fun isOffline(): Boolean {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return effectivePhysicalCapabilities(connectivity) == null
    }

    fun currentNetworkKey(): String {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        return when (val effective = effectivePhysicalCapabilities(connectivity)) {
            null -> "offline"
            else -> {
                val identity = dataSubscriptionTelephony.currentIdentity()
                val country = countrySuffix(identity.networkCountryIso)
                when {
                    effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi:" + wifiSsidHash() + country
                    effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> cellularNetworkKey(identity, country)
                    effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet" + country
                    else -> "other" + country
                }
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
    private fun cellularNetworkKey(
        identity: DataSubscriptionTelephony.NetworkIdentity,
        country: String,
    ): String {
        val operator = identity.operatorMccMnc
            ?.let(::shortHash)
            ?: "unknown"
        return "cellular:$operator$country"
    }

    /** The registered network country is a coarse location hint. The SIM issuer
     * country is deliberately not a fallback: a Russian SIM remains Russian while
     * its owner roams, and using it would pin foreign travel to Russian failure
     * memory. Unknown is better than a wrong country. */
    private fun countrySuffix(country: String?): String =
        country?.let { ";cc=$it" } ?: ""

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
     * PLMN and network country ride the data subscription's registered network,
     * not the SIM issuer. */
    fun currentNetworkFacts(): NetworkFacts {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return NetworkFacts("unknown", null, null, null, validated = false)
        val identity = dataSubscriptionTelephony.currentIdentity()
        val effective = effectivePhysicalCapabilities(connectivity)
            ?: return NetworkFacts("offline", identity.networkCountryIso, null, null, validated = false)
        val validated = effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return when {
            effective.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                NetworkFacts("wifi", identity.networkCountryIso, null, roaming = false, validated = validated)
            effective.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                NetworkFacts(
                    "cellular",
                    identity.networkCountryIso,
                    identity.operatorMccMnc,
                    roaming = !effective.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
                    validated = validated,
                )
            effective.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                NetworkFacts("ethernet", identity.networkCountryIso, null, roaming = false, validated = validated)
            else -> NetworkFacts("other", identity.networkCountryIso, null, null, validated = validated)
        }
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private fun effectivePhysicalCapabilities(connectivity: ConnectivityManager): NetworkCapabilities? {
        val active = connectivity.activeNetwork
        val entries = connectivity.allNetworks.mapNotNull { network ->
            connectivity.getNetworkCapabilities(network)?.let { network to it }
        }
        val signals = entries.map { (network, capabilities) ->
            PhysicalNetworkSignals(
                transport = when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                        PhysicalNetworkSignals.Transport.Wifi
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                        PhysicalNetworkSignals.Transport.Cellular
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                        PhysicalNetworkSignals.Transport.Ethernet
                    else -> PhysicalNetworkSignals.Transport.Other
                },
                hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                isActive = network == active,
            )
        }
        val selected = selectEffectivePhysicalNetwork(signals)
        return if (selected < 0) null else entries[selected].second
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

/** Platform-free view of one physical network for effective-network selection,
 * so the offline predicate stays unit-testable without a ConnectivityManager. */
internal data class PhysicalNetworkSignals(
    val transport: Transport,
    val hasInternet: Boolean,
    val isVpn: Boolean,
    val isActive: Boolean,
) {
    enum class Transport { Wifi, Cellular, Ethernet, Other }
}

/** Index of the network that effectively carries the device's traffic, or -1
 * when no usable physical network exists. Ordering mirrors the system's
 * default-route preference: any Wi-Fi first, then internet-capable cellular,
 * then cellular, finally the active default network itself. Validation state
 * deliberately does not participate: an unvalidated-but-present network is
 * still a network. Our own VPN interface never counts. */
internal fun selectEffectivePhysicalNetwork(signals: List<PhysicalNetworkSignals>): Int {
    fun indexOfFirstNonVpn(predicate: (PhysicalNetworkSignals) -> Boolean): Int =
        signals.indexOfFirst { !it.isVpn && predicate(it) }
    indexOfFirstNonVpn { it.transport == PhysicalNetworkSignals.Transport.Wifi }
        .takeIf { it >= 0 }?.let { return it }
    indexOfFirstNonVpn {
        it.transport == PhysicalNetworkSignals.Transport.Cellular && it.hasInternet
    }.takeIf { it >= 0 }?.let { return it }
    indexOfFirstNonVpn { it.transport == PhysicalNetworkSignals.Transport.Cellular }
        .takeIf { it >= 0 }?.let { return it }
    return indexOfFirstNonVpn { it.isActive }
}
