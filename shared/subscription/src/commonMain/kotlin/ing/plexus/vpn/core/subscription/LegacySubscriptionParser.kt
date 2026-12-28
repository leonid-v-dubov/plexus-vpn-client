package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.domain.BypassCatalogV2
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.core.domain.VkturnMetadata
import ing.plexus.vpn.core.domain.VkturnTerminator
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Parser for the legacy compatibility subscription body: base64-encoded,
 * newline-separated vless share links. The signed v2 profile client is a
 * separate phase; this parser treats the legacy body strictly as a transport
 * format and converts links into typed endpoint models. */
object LegacySubscriptionParser {
    private val uuidPattern = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )
    private val bypassAtomPattern = Regex("(domain:|geosite:|geoip:|full:|keyword:)?[a-z0-9*_.-]+")
    private const val BypassMetadataPrefix = "#plexus-bypass:"
    private const val BypassV2MetadataPrefix = "#plexus-bypass-v2:"
    private const val SplitTunnelV3MetadataPrefix = "#plexus-split-v3:"
    private const val VkturnMetadataPrefix = "#plexus-vkturn:"
    private val splitTunnelAppPattern = Regex("[A-Za-z0-9_.]+")
    private val vkturnTermIdPattern = Regex("[a-z0-9-]+")
    private val vkturnIpv4Pattern = Regex("""(\d{1,3}\.){3}\d{1,3}""")
    private val vkturnHostnamePattern = Regex(
        "([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*",
    )
    private val vkturnSecretPattern = Regex("[A-Za-z0-9+/]+={0,2}")
    private val vkturnKidPattern = Regex("[0-9a-f]{16}")
    private val vkturnCertFpPattern = Regex("[0-9a-f]{64}")

    fun isJsonProfileBody(body: String): Boolean = body.trimStart().startsWith("[")

    fun shareLinks(body: String): List<String> = decodedBody(body)
        .lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("vless://") }
        .toList()

    fun parseEndpoints(body: String): SubscriptionParseResult {
        if (body.isBlank()) return SubscriptionParseResult.Failure(SubscriptionParseError.EmptyBody)
        val lines = decodedBody(body).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val links = lines.filter { it.startsWith("vless://") }
        if (links.isEmpty()) return SubscriptionParseResult.Failure(SubscriptionParseError.NoEndpoints)
        val bypassDomains = lines.firstOrNull { it.startsWith(BypassMetadataPrefix) }
            ?.substringAfter(BypassMetadataPrefix)
            ?.let(::sanitizeBypassDomains)
            .orEmpty()
        val bypassV2 = lines.firstOrNull { it.startsWith(BypassV2MetadataPrefix) }
            ?.substringAfter(BypassV2MetadataPrefix)
            ?.let(::parseBypassV2)
        val splitTunnel = lines.firstOrNull { it.startsWith(SplitTunnelV3MetadataPrefix) }
            ?.substringAfter(SplitTunnelV3MetadataPrefix)
            ?.let(::parseSplitTunnelV3)
        val vkturn = lines.firstOrNull { it.startsWith(VkturnMetadataPrefix) }
            ?.substringAfter(VkturnMetadataPrefix)
            ?.let(::parseVkturnMetadata)
        val endpoints = mutableListOf<Endpoint>()
        for (link in links) {
            val endpoint = parseVlessLink(link)
                ?: return SubscriptionParseResult.Failure(SubscriptionParseError.InvalidEndpoint)
            endpoints += endpoint
        }
        return SubscriptionParseResult.Success(
            endpoints.distinctBy { it.id },
            bypassDomains,
            bypassV2,
            splitTunnel,
            vkturn,
        )
    }

    /** The server owns validation; the client still drops malformed atoms
     * because a foreign subscription can carry the same metadata line. regexp:
     * is deliberately unsupported here exactly as on the server. */
    internal fun sanitizeBypassDomains(raw: String): List<String> {
        val out = linkedSetOf<String>()
        for (entry in raw.split(Regex("""[,;\s]+"""))) {
            val atom = entry.trim().removePrefix("*.").lowercase()
            if (atom.isEmpty()) continue
            if (atom.length > 120 || out.size >= 100 || !bypassAtomPattern.matches(atom)) continue
            out += atom
        }
        return out.toList()
    }

    /** The v2 line is pipe-separated `k=v` pairs: two-letter country keys carry
     * that country's catalog atoms, `custom` carries the per-peer manual state —
     * `none` for a deliberately cleared list, verbatim atoms for a hand-edited
     * one. A default peer has no `custom` key at all, which is what lets clients
     * drop every shipped-default comparison constant: the server is the sole
     * owner of the default-versus-custom distinction. */
    internal fun parseBypassV2(raw: String): BypassCatalogV2 {
        val catalog = linkedMapOf<String, List<String>>()
        var custom: List<String>? = null
        for (pair in raw.trim().split('|')) {
            val key = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (key == "custom") {
                custom = if (value == "none") emptyList() else sanitizeBypassDomains(value)
            } else if (key.length == 2 && key.all { it in 'a'..'z' } && value.isNotEmpty()) {
                val atoms = sanitizeBypassDomains(value)
                if (atoms.isNotEmpty()) catalog[key] = atoms
            }
        }
        return BypassCatalogV2(catalog, custom)
    }

    /** The `#plexus-split-v3` line is pipe-separated `k=v` pairs:
     * `v=1|mode=exclude|updated=<epochMs>|excl=..|incl=..|exclapps=..|inclapps=..`.
     * Unknown keys are ignored for forward compatibility and a duplicated key
     * keeps its first occurrence, exactly like vkturn metadata. Unlike the v2
     * catalog line the v3 line flips routing semantics, so malformed required
     * fields or list atoms discard the whole line: falling back to v2
     * exclusion behavior is safer than applying a partial inversion. */
    internal fun parseSplitTunnelV3(raw: String): SplitTunnelV3? {
        val fields = linkedMapOf<String, String>()
        for (pair in raw.trim().split('|')) {
            val key = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (key.isNotEmpty() && key !in fields) fields[key] = value
        }
        if (fields["v"]?.toIntOrNull() != 1) return null
        val mode = when (fields["mode"]) {
            "exclude" -> SplitTunnelMode.Exclude
            "include" -> SplitTunnelMode.Include
            else -> return null
        }
        val updatedAt = fields["updated"]?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        val excludeDomains = if ("excl" in fields) {
            parseSplitTunnelDomains(fields["excl"]) ?: return null
        } else {
            null
        }
        val includeDomains = if ("incl" in fields) {
            parseSplitTunnelDomains(fields["incl"]) ?: return null
        } else {
            null
        }
        val excludeApps = parseSplitTunnelApps(fields["exclapps"]) ?: return null
        val includeApps = parseSplitTunnelApps(fields["inclapps"]) ?: return null
        if (mode == SplitTunnelMode.Include && includeDomains.isNullOrEmpty() && includeApps.isEmpty()) {
            return null
        }
        val entityModes = parseSplitTunnelEntityModes(fields["appmode"], fields["domainmode"])
        return SplitTunnelV3(
            version = 1,
            mode = mode,
            updatedAtEpochMs = updatedAt,
            excludeDomains = excludeDomains,
            includeDomains = includeDomains,
            excludeApps = excludeApps,
            includeApps = includeApps,
            appMode = entityModes?.first,
            domainMode = entityModes?.second,
        )
    }

    /** The additive `appmode`/`domainmode` keys travel as a pair or not at
     * all — the server never emits half of it. An absent pair is the pre-split
     * contract and means both contours follow the account-wide mode; a
     * malformed value discards the pair only, never the whole line, because
     * the account-wide mode is still a safe whole-state fallback. */
    private fun parseSplitTunnelEntityModes(
        appMode: String?,
        domainMode: String?,
    ): Pair<SplitTunnelMode, SplitTunnelMode>? {
        if (appMode == null && domainMode == null) return null
        fun modeOf(raw: String?): SplitTunnelMode? = when (raw) {
            "exclude" -> SplitTunnelMode.Exclude
            "include" -> SplitTunnelMode.Include
            else -> null
        }
        val app = modeOf(appMode) ?: return null
        val domain = modeOf(domainMode) ?: return null
        return app to domain
    }

    /** Null key absence is meaningful for domain lists: exclusion then keeps
     * catalog behavior. `none` (and a present-but-empty value, which the server
     * never emits) is the deliberately cleared list. Any malformed atom rejects
     * the whole v3 line rather than silently narrowing an inversion. */
    private fun parseSplitTunnelDomains(raw: String?): List<String>? {
        if (raw == null) return null
        if (raw == "none" || raw.isBlank()) return emptyList()
        val out = linkedSetOf<String>()
        for (entry in raw.split(Regex("""[,;\s]+"""))) {
            val atom = entry.trim().removePrefix("*.").lowercase()
            if (atom.isEmpty()) continue
            if (atom.length > 120 || out.size >= 100 || !bypassAtomPattern.matches(atom)) return null
            out += atom
        }
        return out.toList()
    }

    /** App package names are opaque strings mirrored from the account state;
     * absent and empty both mean no apps. Validation matches the server exactly
     * enough to reject foreign or corrupted inversion metadata wholesale. */
    private fun parseSplitTunnelApps(raw: String?): List<String>? {
        if (raw.isNullOrBlank()) return emptyList()
        val out = linkedSetOf<String>()
        for (entry in raw.split(Regex("""[,;\s]+"""))) {
            val app = entry.trim()
            if (app.isEmpty()) continue
            if (app.length > 120 || out.size >= 200 || !splitTunnelAppPattern.matches(app)) return null
            out += app
        }
        if (out.joinToString(",").length > 8000) return null
        return out.toList()
    }

    /** The `#plexus-vkturn` line is pipe-separated `k=v` pairs:
     * `v=2|term=<id>:<host>:<port>@<certfp>[,<id2>:<host2>:<port2>@<certfp2>]|kid=<16hex>|usec=<base64>|streams=<n>`.
     * Protocol v2 carries per-user material: `kid` is the key locator the
     * terminator uses to derive the same user secret from its fleet master
     * key, `usec` is this subscription's own derived secret, and each
     * terminator entry pins its media certificate by SHA-256 fingerprint.
     * Validation is fail-closed like the rest of the transport surface: the
     * metadata is credential material the client only partially understands,
     * so ANY malformed required element discards the whole line and the parse
     * itself still succeeds. v=1 lines (fleet-wide shared secret) are
     * deliberately rejected — the cutover is hard and the legacy shape must
     * never be enabled again. Unknown keys are ignored for forward
     * compatibility; a duplicated key keeps its first occurrence. */
    internal fun parseVkturnMetadata(raw: String): VkturnMetadata? {
        val fields = linkedMapOf<String, String>()
        for (pair in raw.trim().split('|')) {
            val key = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (key.isNotEmpty() && key !in fields) fields[key] = value
        }
        if (fields["v"]?.toIntOrNull() != 2) return null
        val terminators = fields["term"]
            ?.takeIf { it.isNotEmpty() }
            ?.split(',')
            ?.map { entry ->
                val atSplit = entry.trim().split('@')
                if (atSplit.size != 2) return null
                val fp = atSplit[1]
                if (!vkturnCertFpPattern.matches(fp)) return null
                val parts = atSplit[0].split(':')
                if (parts.size != 3) return null
                val port = parts[2].toIntOrNull() ?: return null
                if (!vkturnTermIdPattern.matches(parts[0])) return null
                if (!isVkturnTerminatorHost(parts[1])) return null
                if (port !in 1..65535) return null
                VkturnTerminator(parts[0], parts[1], port, fp)
            }
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val kid = fields["kid"]
            ?.takeIf { vkturnKidPattern.matches(it) }
            ?: return null
        val usecret = fields["usec"]
            ?.takeIf { vkturnSecretPattern.matches(it) }
            ?.takeIf { decodedLength(it) >= 16 }
            ?: return null
        val streams = fields["streams"]?.toIntOrNull()?.takeIf { it in 1..8 } ?: return null
        return VkturnMetadata(version = 2, terminators = terminators, kid = kid, userSecret = usecret, streams = streams)
    }

    private fun isVkturnTerminatorHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (vkturnIpv4Pattern.matches(host)) {
            return host.split('.').all { it.toInt() <= 255 }
        }
        return vkturnHostnamePattern.matches(host)
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodedLength(base64Value: String): Int {
        val padded = base64Value + "=".repeat((4 - base64Value.length % 4) % 4)
        return runCatching { Base64.decode(padded).size }.getOrDefault(0)
    }

    private fun parseVlessLink(link: String): Endpoint? {
        val withoutScheme = link.removePrefix("vless://")
        val beforeFragment = withoutScheme.substringBefore('#')
        val fragment = withoutScheme.substringAfter('#', "")
        val authority = beforeFragment.substringBefore('?')
        val queryText = beforeFragment.substringAfter('?', "")
        val separator = authority.lastIndexOf('@')
        if (separator <= 0 || separator == authority.lastIndex) return null
        val uuid = percentDecode(authority.substring(0, separator))
        if (!uuidPattern.matches(uuid)) return null
        val hostPort = authority.substring(separator + 1)
        val host: String
        val portText: String
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1 || close + 1 >= hostPort.length || hostPort[close + 1] != ':') return null
            host = hostPort.substring(1, close)
            portText = hostPort.substring(close + 2)
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon <= 0 || colon == hostPort.lastIndex) return null
            host = hostPort.substring(0, colon)
            portText = hostPort.substring(colon + 1)
        }
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535 || host.isBlank()) return null
        val query = parseQuery(queryText)
        val transport = (query["type"] ?: "tcp").lowercase()
        val security = (query["security"] ?: "").lowercase()
        val normalizedTransport = if (transport == "splithttp") "xhttp" else transport
        val protocol = when {
            normalizedTransport == "xhttp" && security == "reality" -> TransportProtocol.VlessXhttp
            normalizedTransport == "xhttp" && security == "tls" -> TransportProtocol.VlessXhttp
            normalizedTransport == "tcp" && security == "reality" -> TransportProtocol.VlessReality
            normalizedTransport == "tcp" && security == "tls" -> TransportProtocol.VlessTls
            else -> TransportProtocol.Unsupported
        }
        val path = query["path"]
        val hostHeader = query["host"]
        val sni = query["sni"]
        val flow = query["flow"]
        val publicKey = query["pbk"]
        val shortId = query["sid"]
        val spiderX = query["spiderx"] ?: query["spx"]
        val fingerprint = query["fp"]
        val packetEncoding = query["packetEncoding"] ?: query["packetencoding"]
        // The port is deliberately excluded: throttling moves the same logical
        // endpoint between the fast and slow lanes of the same host, and the
        // endpoint id must survive that transition so health history and the
        // user's manual selection are not reset twice a day. Distinct services
        // never share host+uuid+transport parameters while differing only in port —
        // but relay exit lanes DO exactly that: a per-exit lane is the same host,
        // decoys and keys as the relay's main lane and differs only in port. The
        // server-supplied route id is what separates those logical endpoints, and
        // it is invariant across the throttle lane move, so keying on it preserves
        // the original stability contract while keeping lane endpoints distinct.
        val canonicalFields = mutableListOf(
            uuid, host, security, normalizedTransport, sni.orEmpty(),
            publicKey.orEmpty(), shortId.orEmpty(), flow.orEmpty(), path.orEmpty(), hostHeader.orEmpty(),
        )
        // Unrouted legacy links must hash byte-identically to the pre-route
        // scheme, so the route segment joins the canonical form only when the
        // server actually supplies one.
        query["plexus-route"]?.lowercase()?.let(canonicalFields::add)
        val canonical = canonicalFields.joinToString("|")
        return Endpoint(
            id = "vless-" + stableHexHash(canonical),
            title = displayTitle(fragment, host),
            protocol = protocol,
            server = host,
            port = port,
            uuid = uuid,
            security = security,
            transport = normalizedTransport,
            sni = sni,
            flow = flow,
            publicKey = publicKey,
            shortId = shortId,
            spiderX = spiderX,
            fingerprint = fingerprint,
            path = path,
            hostHeader = hostHeader,
            packetEncoding = packetEncoding,
            routeClass = routeClass(
                fragment,
                protocol,
                query["plexus-route"],
                security,
                normalizedTransport,
                parseEntryCountry(query["plexus-geo"]),
            ),
            routeId = query["plexus-route"]?.lowercase(),
            routePriority = query["plexus-prio"]?.trim()?.toIntOrNull(),
            entryCountry = parseEntryCountry(query["plexus-geo"]),
            laneLatencyMs = query["plexus-lane-ms"]?.trim()?.toIntOrNull(),
            laneConnectMs = query["plexus-lane-connect-ms"]?.trim()?.toIntOrNull(),
            laneDown = query["plexus-lane-down"]?.trim() == "1",
        )
    }

    /** The entry-country marker must be a lowercase ISO alpha-2 code;
     *  malformed or absent values degrade to null so the selection policy
     *  falls back to its legacy relay heuristics exactly. */
    private fun parseEntryCountry(raw: String?): String? {
        val value = raw?.trim()?.lowercase() ?: return null
        return if (value.length == 2 && value.all { it in 'a'..'z' }) value else null
    }

    private fun routeClass(
        fragment: String,
        protocol: TransportProtocol,
        routeHint: String?,
        security: String,
        transport: String,
        entryCountry: String?,
    ): EndpointRouteClass {
        val hint = routeHint?.lowercase()
        when (hint) {
            "reality", "reality-ru", "reality-v6", "reality-alt", "reality-vk",
            "xhttp-reality", "xhttp-reality-v6",
            -> return EndpointRouteClass.Direct
            "xhttp" -> return EndpointRouteClass.XhttpFallback
            "ru-exit" -> return EndpointRouteClass.MskRelay
        }
        if (hint != null && (
                hint.startsWith("reality-msk") ||
                    hint.startsWith("xhttp-reality-msk") ||
                    hint.startsWith("xhttp-msk") ||
                    hint.startsWith("xhttp-relay-msk")
                )
        ) {
            return EndpointRouteClass.MskRelay
        }
        val decoded = percentDecode(fragment).lowercase()
        return when {
            entryCountry != null -> EndpointRouteClass.MskRelay
            "msk" in decoded || "moscow" in decoded || "ru-exit" in decoded ||
                ((decoded.startsWith("plexus-vless") || decoded.startsWith("plexus-vpn")) && "exit" in decoded) ->
                EndpointRouteClass.MskRelay
            transport == "xhttp" && security == "reality" -> EndpointRouteClass.Direct
            protocol == TransportProtocol.VlessXhttp || decoded.startsWith("plexus-cf") -> EndpointRouteClass.XhttpFallback
            protocol == TransportProtocol.VlessReality || protocol == TransportProtocol.VlessTls -> EndpointRouteClass.Direct
            else -> EndpointRouteClass.Unknown
        }
    }

    /** The server-supplied fragment is user-facing, while legacy fallback tags
     * can contain route mechanics. Keep location/account meaning and strip the
     * mechanics instead of exposing raw internal names such as relay tags. */
    private fun displayTitle(fragment: String, host: String): String {
        val decoded = percentDecode(fragment)
            .replace(Regex("[\\u0000-\\u001f\\u007f]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (decoded.isBlank()) return host
        val lower = decoded.lowercase()
        if (lower.startsWith("plexus-vless") || lower.startsWith("plexus-cf")) {
            return if ("exit" in lower) "Moscow" else "Helsinki"
        }
        val firstPart = decoded.substringBefore('·').trim()
        val withoutBrand = firstPart.removePrefix("Plexus").trim()
        return withoutBrand.ifBlank { firstPart.ifBlank { host } }
    }

    private fun parseQuery(queryText: String): Map<String, String> {
        if (queryText.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (part in queryText.split('&')) {
            if (part.isBlank()) continue
            val key = percentDecode(part.substringBefore('=')).lowercase()
            val value = percentDecode(part.substringAfter('=', ""))
            if (key.isNotBlank()) out[key] = value
        }
        return out
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodedBody(body: String): String {
        val trimmed = body.trim()
        if (trimmed.contains("vless://")) return trimmed
        val compact = trimmed.filterNot { it.isWhitespace() }
        if (compact.isEmpty()) return ""
        val padded = when (compact.length % 4) {
            0 -> compact
            2 -> compact + "=="
            3 -> compact + "="
            else -> return trimmed
        }
        for (urlSafe in listOf(false, true)) {
            val decoded = runCatching {
                val bytes = if (urlSafe) Base64.UrlSafe.decode(padded) else Base64.decode(padded)
                bytes.decodeToString()
            }.getOrNull()
            if (decoded != null && decoded.contains("vless://")) return decoded
        }
        return trimmed
    }

    private fun percentDecode(value: String): String {
        val bytes = mutableListOf<Byte>()
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '%' && index + 2 < value.length) {
                val high = hex(value[index + 1])
                val low = hex(value[index + 2])
                if (high >= 0 && low >= 0) {
                    bytes += ((high shl 4) or low).toByte()
                    index += 3
                    continue
                }
            }
            val decodedChar = if (ch == '+') " " else ch.toString()
            bytes += decodedChar.encodeToByteArray().toList()
            index++
        }
        return runCatching { bytes.toByteArray().decodeToString() }.getOrDefault(value)
    }

    private fun hex(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun stableHexHash(value: String): String {
        var hash = -3750763034362895579L
        for (byte in value.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xff)
            hash *= 1099511628211L
        }
        val chars = "0123456789abcdef"
        val out = StringBuilder(16)
        for (shift in 60 downTo 0 step 4) {
            out.append(chars[((hash ushr shift) and 0xf).toInt()])
        }
        return out.toString()
    }
}

enum class SubscriptionParseError {
    EmptyBody,
    NoEndpoints,
    InvalidEndpoint,
}

sealed interface SubscriptionParseResult {
    data class Success(
        val endpoints: List<Endpoint>,
        val bypassDomains: List<String> = emptyList(),
        val bypassV2: BypassCatalogV2? = null,
        val splitTunnel: SplitTunnelV3? = null,
        val vkturn: VkturnMetadata? = null,
    ) : SubscriptionParseResult
    data class Failure(val error: SubscriptionParseError) : SubscriptionParseResult
}
