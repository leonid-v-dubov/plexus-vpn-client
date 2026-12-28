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
    val spiderX: String? = null,
    val fingerprint: String? = null,
    val path: String? = null,
    val hostHeader: String? = null,
    val packetEncoding: String? = null,
    val routeClass: EndpointRouteClass = EndpointRouteClass.Unknown,
    /** Server-supplied route identifier (plexus-route). Local ordering metadata
     * plus user-initiated diagnostics only — never automatic telemetry. */
    val routeId: String? = null,
    val routePriority: Int? = null,
    /** Server-published entry country of relay routes (`plexus-geo` marker),
     *  lowercase ISO alpha-2. Explicit metadata replacing the relay name
     *  heuristics; null for pre-marker subscriptions and non-relay routes.
     *  Local ordering input only — never transmitted anywhere. */
    val entryCountry: String? = null,
    /** Server full-request probe duration of the relay→exit lane
     * (`plexus-lane-ms`). This is lane health/quality evidence, not network
     * RTT: the HTTPS probe costs several round trips plus target processing.
     * It must not be added to entry RTT for a user-facing ping. Null for
     * direct routes, pre-probe subscriptions and relays without lane telemetry.
     * Local selection input only — never transmitted. */
    val laneLatencyMs: Int? = null,
    /** Server-measured CONNECT round trip of the relay→exit lane
     * (`plexus-lane-connect-ms`). Unlike the full HTTPS probe duration this is
     * the lane timing that may be summed with the locally measured entry
     * handshake RTT for a user-facing full-path estimate. It still includes
     * the fixed exit→probe-target connect, so it is an estimate rather than a
     * bare propagation RTT, but it is homogeneous across exits and therefore
     * honest for comparison. Null when the producer predates connect timing or
     * the lane probe failed. */
    val laneConnectMs: Int? = null,
    /** Server-published hysteresis verdict that this route's lane is degraded
     * (`plexus-lane-down=1`). The damped server evidence already arrives as a
     * lowered routePriority; this marker lets the client treat the path as a
     * last-resort candidate regardless of local evidence freshness. */
    val laneDown: Boolean = false,
)

/** Local endpoint-selection sentinel ids persisted inside subscription
 * snapshots. They are not server route ids and must never be transmitted. */
object EndpointSelectionIds {
    const val AutomaticFastestEu = "automatic:fastest-eu"
}

data class QuotaSnapshot(
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val expiresAtEpochSeconds: Long? = null,
    val dailyUsedBytes: Long? = null,
    val dailyTotalBytes: Long? = null,
    val dailyResetAtEpochSeconds: Long? = null,
)

/** The server-published v2 bypass catalog state parsed off the
 * `#plexus-bypass-v2` subscription line. Null for pre-v2 servers or legacy
 * cached snapshots — resolution then falls back to the frozen bundled path. */
data class BypassCatalogV2(
    val countryAtoms: Map<String, List<String>> = emptyMap(),
    /** Null means the peer rides the server default and resolves the catalog
     * for its network country; an empty list is a deliberately cleared bypass;
     * atoms are a hand-edited list applied verbatim in any country. */
    val customAtoms: List<String>? = null,
)

enum class SplitTunnelMode {
    Exclude,
    Include,
}

/** Device-local DNS filtering input for the xray compiler. The master switch
 * controls whether plaintext DNS is intercepted at all; the category switches
 * only select which block rules are present. Allowlist atoms are normalized
 * parent domains without a `domain:` prefix. This state is local-only and is
 * not part of subscription or split-tunnel account synchronization. */
data class DnsFilterConfig(
    val enabled: Boolean = false,
    val blockAdsTrackers: Boolean = true,
    val blockThreats: Boolean = true,
    val allowlist: List<String> = emptyList(),
)

/** Account-owned bidirectional split-tunnel state parsed off the
 * `#plexus-split-v3` subscription line. The line exists only when the owner
 * opted into account synchronization; older servers and sync-disabled accounts
 * carry null instead. Domain lists preserve the server-side null/empty
 * distinction: null means unset (exclusion therefore keeps catalog behavior),
 * while an empty list is deliberately cleared. App lists have no such
 * distinction — absent and empty both mean no apps. */
data class SplitTunnelV3(
    val version: Int,
    val mode: SplitTunnelMode,
    val updatedAtEpochMs: Long,
    val excludeDomains: List<String>? = null,
    val includeDomains: List<String>? = null,
    val excludeApps: List<String> = emptyList(),
    val includeApps: List<String> = emptyList(),
    /** Per-entity contour modes of the redesigned client. Null means the peer
     * wrote the state before the additive contract (or never knew it): both
     * contours then follow the account-wide [mode]. Either both are present or
     * neither is — the server rejects half-written pairs. */
    val appMode: SplitTunnelMode? = null,
    val domainMode: SplitTunnelMode? = null,
) {
    /** Effective per-entity modes with the legacy fallback applied. */
    val effectiveAppMode: SplitTunnelMode get() = appMode ?: mode
    val effectiveDomainMode: SplitTunnelMode get() = domainMode ?: mode
}

/** One vkturn fallback terminator advertised by the subscription metadata:
 * a logical id plus the reachable host:port of that terminator, and — since
 * protocol v2 — the SHA-256 fingerprint of its stable media certificate as
 * lowercase hex. The client pins that fingerprint during the media handshake,
 * so a relay-path attacker cannot terminate the session even when holding a
 * leaked per-user secret. Terminators only forward to our own VPN ingress;
 * they carry no credentials themselves. */
data class VkturnTerminator(
    val id: String,
    val host: String,
    val port: Int,
    val certFingerprint: String = "",
)

/** Server-published vkturn fallback transport metadata parsed off the
 * `#plexus-vkturn` subscription line. Protocol v2 carries per-user material:
 * [kid] locates the key the terminator derives from its fleet master key and
 * [userSecret] is this subscription's own derived secret — a leaked document
 * never authorizes anyone beyond its owner, and the master key never leaves
 * the servers. The material is credential-shaped exactly like the
 * subscription URL itself: it may only live in memory and in the encrypted
 * snapshot store, never in logs or diagnostics. Null for terminator-less
 * fleets and pre-vkturn snapshots. */
data class VkturnMetadata(
    val version: Int,
    val terminators: List<VkturnTerminator>,
    val kid: String = "",
    val userSecret: String,
    val streams: Int,
)

/** Persisted per-installation vkturn device peer. The private key is the most
 * sensitive credential material in the client: it exists only in memory and in
 * the encrypted store, never in logs, diagnostics or plaintext files.
 * `h1`..`h4` are unsigned 32-bit magic headers carried as Long because the
 * values can exceed Int.MAX_VALUE. `subscriptionUrl` records which
 * subscription the peer was minted against. */
data class VkturnDeviceState(
    val deviceId: String,
    val privateKey: String,
    val publicKey: String,
    val address: String,
    val serverPublicKey: String,
    val jc: Int? = null,
    val jmin: Int? = null,
    val jmax: Int? = null,
    val s1: Int? = null,
    val s2: Int? = null,
    val h1: Long? = null,
    val h2: Long? = null,
    val h3: Long? = null,
    val h4: Long? = null,
    val mtu: Int,
    val persistentKeepalive: Int,
    val subscriptionUrl: String,
    val mintedAtEpochSeconds: Long,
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
    val bypassV2: BypassCatalogV2? = null,
    /** Synced account-owned split-tunnel state; null when the subscription
     * carries no `#plexus-split-v3` line or the owner never opted in. */
    val splitTunnel: SplitTunnelV3? = null,
    /** vkturn fallback transport metadata; null when the subscription carries
     * no `#plexus-vkturn` line or the fleet has no terminator configured. */
    val vkturn: VkturnMetadata? = null,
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
