package ing.plexus.vpn.core.api

/** Network boundary for Plexus backend access. Implementations are platform
 * provided so certificate pinning and credential storage can live at the
 * platform edge rather than inside product logic. */
interface SubscriptionTransport {
    fun GET(url: String, accept: String): String
}

class SubscriptionApi(private val transport: SubscriptionTransport) {
    fun fetchLegacyShareLinks(subscriptionUrl: String): String =
        transport.GET(subscriptionUrl, "text/plain")

    fun fetchFullClientConfigs(subscriptionUrl: String): String =
        transport.GET(subscriptionUrl, "application/json")
}
