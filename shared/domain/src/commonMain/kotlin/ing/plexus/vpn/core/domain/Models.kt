package ing.plexus.vpn.core.domain

enum class TransportProtocol {
    VlessReality,
    VlessXhttp,
    AmneziaWg,
}

enum class EndpointHealth {
    Good,
    Degraded,
    Down,
    Unknown,
}

data class Endpoint(
    val id: String,
    val title: String,
    val protocol: TransportProtocol,
    val health: EndpointHealth = EndpointHealth.Unknown,
    val latencyMs: Int? = null,
    val multiHop: Boolean = false,
)

data class QuotaSnapshot(
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val expiresAtEpochSeconds: Long? = null,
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
