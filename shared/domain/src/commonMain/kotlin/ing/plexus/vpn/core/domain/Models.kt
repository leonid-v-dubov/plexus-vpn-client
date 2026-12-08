package ing.plexus.vpn.core.domain

enum class TransportProtocol {
    VlessReality,
    VlessTls,
    VlessXhttp,
    AmneziaWg,
    Unsupported,
}

enum class EndpointHealth {
    Good,
    Degraded,
    Down,
    Unknown,
}

enum class EndpointRouteClass {
    MskRelay,
    Direct,
    XhttpFallback,
    Unknown,
}

/** Platform-neutral endpoint model. The connection fields are credential-bearing
 * configuration input, not diagnostics: they must never be written to logs. */
data class Endpoint(
    val id: String,
    val title: String,
    val protocol: TransportProtocol,
    val health: EndpointHealth = EndpointHealth.Unknown,
    val latencyMs: Int? = null,
    val multiHop: Boolean = false,
    val server: String = "",
    val port: Int = 0,
    val uuid: String = "",
    val security: String = "",
    val transport: String = "",
    val sni: String? = null,
    val flow: String? = null,
    val publicKey: String? = null,
    val shortId: String? = null,
    val fingerprint: String? = null,
    val path: String? = null,
    val hostHeader: String? = null,
    val packetEncoding: String? = null,
    val routeClass: EndpointRouteClass = EndpointRouteClass.Unknown,
    /** Server-supplied route identifier (plexus-route). Local ordering metadata
     * only — never user-facing and never transmitted anywhere. */
    val routeId: String? = null,
    val routePriority: Int? = null,
)

data class QuotaSnapshot(
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val expiresAtEpochSeconds: Long? = null,
    val dailyUsedBytes: Long? = null,
    val dailyTotalBytes: Long? = null,
    val dailyResetAtEpochSeconds: Long? = null,
)

/** Locally cached subscription state. The URL and endpoint UUIDs are credential
 * material and platform stores must persist this snapshot encrypted at rest. */
data class SubscriptionSnapshot(
    val subscriptionUrl: String,
    val endpoints: List<Endpoint> = emptyList(),
    val selectedEndpointId: String? = null,
    val profileTitle: String? = null,
    val quota: QuotaSnapshot = QuotaSnapshot(),
    val fetchedAtEpochSeconds: Long? = null,
    val updateIntervalHours: Int? = null,
    /** Server-published domain atoms routed outside the tunnel. Empty means
     * either an older server or a peer with no domain bypass configured. */
    val bypassDomains: List<String> = emptyList(),
)

data class RoutePolicy(
    val captureIpv4: Boolean = true,
    val captureIpv6: Boolean = true,
    val dnsServers: List<String> = listOf("1.1.1.1"),
    val allowedApplications: Set<String> = emptySet(),
    val disallowedApplications: Set<String> = emptySet(),
)

data class TunnelConfig(
    val endpoint: Endpoint,
    val engineConfigJson: String,
    val policy: RoutePolicy = RoutePolicy(),
)
