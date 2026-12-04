package ing.plexus.vpn.core.api

/** Network boundary for Plexus backend access. Implementations are platform
 * provided so certificate validation and credential handling stay at the
 * platform edge rather than inside product logic. Header names are lowercase. */
interface SubscriptionTransport {
    fun GET(url: String, accept: String): SubscriptionTransportResult
}

data class SubscriptionHttpResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

enum class SubscriptionTransportFailureKind {
    InvalidUrl,
    Http,
    Tls,
    Network,
}

sealed interface SubscriptionTransportResult {
    data class Success(val response: SubscriptionHttpResponse) : SubscriptionTransportResult
    data class Failure(
        val kind: SubscriptionTransportFailureKind,
        val status: Int? = null,
    ) : SubscriptionTransportResult
}

class SubscriptionApi(private val transport: SubscriptionTransport) {
    fun fetchLegacyShareLinks(subscriptionUrl: String): SubscriptionTransportResult =
        transport.GET(subscriptionUrl, "text/plain, */*")
}
