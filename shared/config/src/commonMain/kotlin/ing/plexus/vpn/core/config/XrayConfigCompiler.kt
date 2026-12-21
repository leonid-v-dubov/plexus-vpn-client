package ing.plexus.vpn.core.config

import ing.plexus.vpn.core.domain.DnsFilterConfig
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Deterministic xray configuration compiler. The abstract endpoint model is
 * first rendered into the same desktop-style client config shape the backend
 * serves for compatibility clients; Android then replaces exactly that inbound
 * shape with xray-core's native TUN inbound and injects the runtime fd. */
object XrayConfigCompiler {
    private val json = Json

    /** Local-network destinations cannot be reached through a consumer VPN
     * exit: the exit is not on the user's LAN, so proxying them only breaks
     * local connectivity without a privacy benefit. Send them direct inside
     * xray before any user split rules. The list covers RFC1918, carrier-grade
     * NAT, loopback/link-local, multicast and limited broadcast with explicit
     * CIDRs instead of geoip:private so the rule does not depend on a bundled
     * geoip database. This also covers DNS queries addressed directly at home
     * routers, carrier-private resolvers or loopback stubs. Whitelist
     * suppress-bypass mode keeps this local carve-out: suppression exists for
     * Internet bypasses that would blackhole, not for local reachability. */
    private val localNetworkCidrs = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
        "169.254.0.0/16", "127.0.0.0/8", "255.255.255.255/32", "224.0.0.0/4",
        "::1/128", "fc00::/7", "fe80::/10", "ff00::/8",
    )

    fun clientConfig(
        endpoint: Endpoint,
        bypassDomains: List<String> = emptyList(),
        splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Exclude,
        dnsFilter: DnsFilterConfig = DnsFilterConfig(),
    ): String {
        if (endpoint.server.isBlank() || endpoint.port !in 1..65535 || endpoint.uuid.isBlank()) {
            throw IllegalArgumentException("endpoint endpoint fields are incomplete")
        }
        val proxy = when (endpoint.protocol) {
            TransportProtocol.VlessReality -> realityOutbound(endpoint)
            TransportProtocol.VlessTls -> tlsOutbound(endpoint)
            TransportProtocol.VlessXhttp -> xhttpOutbound(endpoint)
            else -> throw IllegalArgumentException("unsupported endpoint protocol")
        }
        return clientConfigJson(
            endpoint.title,
            proxy,
            routingRules(bypassDomains, splitTunnelMode, dnsFilter),
            dnsFilter,
        )
    }

    /** The vkturn unified-path variant: identical tun inbound, routing and
     * bypass treatment as [clientConfig], but the default (non-bypass) outbound
     * is an auth-less socks5 hop to the loopback port of the in-process
     * amneziawg netstack daemon instead of vless. The port only exists once the
     * daemon is up, so this is compiled at connect-attempt time.
     * [suppressBypass] drops user-controlled Internet direct routing rules:
     * whitelist-mode evidence that nothing RU passes direct anymore means
     * Internet bypass traffic must ride the tunnel too or it is blackholed.
     * The local-network system carve-out remains direct because it is LAN
     * reachability, not an Internet bypass. */
    fun vkturnClientConfig(
        endpoint: Endpoint,
        socksPort: Int,
        bypassDomains: List<String> = emptyList(),
        suppressBypass: Boolean = false,
        splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Exclude,
        dnsFilter: DnsFilterConfig = DnsFilterConfig(),
    ): String {
        if (socksPort !in 1..65535) {
            throw IllegalArgumentException("socks port out of range")
        }
        val proxy = buildJsonObject {
            put("protocol", "socks")
            put("tag", "proxy")
            put("settings", buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("address", "127.0.0.1")
                        put("port", socksPort)
                    })
                }
            })
        }
        val suppressDirects = suppressBypass && splitTunnelMode == SplitTunnelMode.Exclude
        val effectiveAtoms = if (suppressDirects) {
            emptyList()
        } else {
            bypassDomains
        }
        val rules = routingRules(effectiveAtoms, splitTunnelMode, dnsFilter)
        return clientConfigJson(endpoint.title, proxy, rules, dnsFilter)
    }

    private fun clientConfigJson(
        remarks: String,
        proxy: JsonObject,
        rules: JsonArray,
        dnsFilter: DnsFilterConfig,
    ): String {
        val config = buildJsonObject {
            put("remarks", remarks)
            put("log", buildJsonObject {
                put("loglevel", "warning")
            })
            if (dnsFilter.enabled) {
                put("dns", buildJsonObject {
                    put("tag", "dns-vpn")
                    put("queryStrategy", "UseIP")
                    putJsonArray("servers") {
                        add(JsonPrimitive("tcp://1.1.1.1"))
                        add(JsonPrimitive("tcp://1.0.0.1"))
                    }
                })
            }
            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("listen", "127.0.0.1")
                    put("port", 10808)
                    put("protocol", "socks")
                    put("settings", buildJsonObject {
                        put("auth", "noauth")
                        put("udp", true)
                    })
                    put("sniffing", buildJsonObject {
                        put("enabled", true)
                        put("destOverride", JsonArray(listOf(JsonPrimitive("http"), JsonPrimitive("tls"), JsonPrimitive("quic"))))
                    })
                })
            }
            putJsonArray("outbounds") {
                add(proxy)
                if (dnsFilter.enabled) add(dnsFilterOutbound(dnsFilter)) else add(dnsForwardOutbound())
                add(buildJsonObject {
                    put("protocol", "freedom")
                    put("tag", "direct")
                })
            }
            put("routing", buildJsonObject {
                put("domainStrategy", "IPIfNonMatch")
                put("rules", rules)
            })
        }
        return json.encodeToString(JsonObject.serializer(), config)
    }

    fun androidTunConfig(
        clientConfigJson: String,
        tunFd: Int,
        blockedProcessUids: Set<Int> = emptySet(),
        proxiedProcessUids: Set<Int> = emptySet(),
        metricsPort: Int? = null,
        dnsFilterAssetDir: String? = null,
    ): String {
        val input = Json.parseToJsonElement(clientConfigJson).jsonObject
        val out = input.toMutableMap()
        val existingEnv = input["env"] as? JsonObject
        val env = existingEnv?.toMutableMap() ?: mutableMapOf()
        env.remove("XRAY_TUN_FD")
        env["xray.tun.fd"] = JsonPrimitive(tunFd.toString())
        if (!dnsFilterAssetDir.isNullOrBlank()) {
            env["xray.location.asset"] = JsonPrimitive(dnsFilterAssetDir)
        }
        out["env"] = JsonObject(env)
        val existingLog = input["log"] as? JsonObject
        val log = existingLog?.toMutableMap() ?: mutableMapOf()
        log.remove("loglevel")
        log["logLevel"] = JsonPrimitive("warning")
        log["access"] = JsonPrimitive("none")
        log["dnsLog"] = JsonPrimitive(false)
        out["log"] = JsonObject(log)
        out["inbounds"] = JsonArray(listOf(tunInbound(input)))
        hardenAgainstForcedTunBinding(input, out, blockedProcessUids, proxiedProcessUids)
        if (metricsPort != null) injectTrafficMetrics(out, metricsPort)
        return json.encodeToString(JsonObject.serializer(), JsonObject(out))
    }

    private fun hardenAgainstForcedTunBinding(
        input: JsonObject,
        out: MutableMap<String, JsonElement>,
        blockedProcessUids: Set<Int>,
        proxiedProcessUids: Set<Int>,
    ) {
        val outbounds = (input["outbounds"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        outbounds += buildJsonObject {
            put("protocol", "blackhole")
            put("tag", "block")
        }
        out["outbounds"] = JsonArray(outbounds)

        val routing = (input["routing"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val rules = (routing["rules"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        rules.add(0, buildJsonObject {
            put("type", "field")
            putJsonArray("process") {
                add(JsonPrimitive("-1"))
            }
            put("outboundTag", "block")
        })
        if (blockedProcessUids.isNotEmpty()) {
            rules.add(1, buildJsonObject {
                put("type", "field")
                putJsonArray("process") {
                    blockedProcessUids.sorted().forEach { uid -> add(JsonPrimitive(uid.toString())) }
                }
                put("outboundTag", "block")
            })
        }
        if (proxiedProcessUids.isNotEmpty()) {
            val securityRuleCount = 1 + if (blockedProcessUids.isEmpty()) 0 else 1
            val dnsRuleIndex = rules.indexOfFirst { rule ->
                val obj = rule as? JsonObject
                val tag = (obj?.get("outboundTag") as? JsonPrimitive)?.content
                (tag == "dns-filter" || tag == "dns-forward" || tag == "proxy") &&
                    (obj["port"] as? JsonPrimitive)?.content == "53"
            }
            // The LAN carve-out and DNS invariant are system rules, not user
            // split-tunnel choices. App-owner capture starts after them; with
            // filtering this is after dns-filter, otherwise after the explicit
            // plaintext-DNS forwarding rule.
            val insertIndex = if (dnsRuleIndex >= 0) dnsRuleIndex + 1 else securityRuleCount
            rules.add(insertIndex, buildJsonObject {
                put("type", "field")
                putJsonArray("process") {
                    proxiedProcessUids.sorted().forEach { uid -> add(JsonPrimitive(uid.toString())) }
                }
                put("outboundTag", "proxy")
            })
        }
        routing["rules"] = JsonArray(rules)
        out["routing"] = JsonObject(routing)
    }

    /** Loopback-only xray metrics endpoint plus outbound byte counters. The
     * metrics HTTP listener is bound to 127.0.0.1 by the engine itself and never
     * enters the tunnel; it exposes only aggregate per-outbound byte counters
     * (no destinations, no payload metadata) so the app can split local traffic
     * consumption into proxied and direct classes. */
    private fun injectTrafficMetrics(out: MutableMap<String, JsonElement>, metricsPort: Int) {
        require(metricsPort in 1..65535) { "metrics port out of range" }
        out["stats"] = buildJsonObject {}
        out["policy"] = buildJsonObject {
            put("system", buildJsonObject {
                put("statsOutboundUplink", true)
                put("statsOutboundDownlink", true)
            })
        }
        out["metrics"] = buildJsonObject {
            put("listen", "127.0.0.1:$metricsPort")
        }
    }

    private fun dnsFilterOutbound(dnsFilter: DnsFilterConfig): JsonObject {
        val rules = mutableListOf<JsonObject>()
        val allowlist = dnsFilter.allowlist.mapNotNull(::normalizeDnsFilterAllowlistDomain).distinct()
        if (allowlist.isNotEmpty()) {
            rules += buildJsonObject {
                put("action", "direct")
                put("domain", JsonArray(allowlist.map(::JsonPrimitive)))
            }
        }
        if (dnsFilter.blockAdsTrackers) {
            rules += dnsFilterBlockRule("ext:plexus-filter.dat:ADTRACK")
        }
        if (dnsFilter.blockThreats) {
            rules += dnsFilterBlockRule("ext:plexus-filter.dat:THREAT")
        }
        if (dnsFilter.blockAdsTrackers) {
            rules += dnsFilterDirectRule("ext:plexus-filter.dat:ADEX")
            rules += dnsFilterBlockRule("ext:plexus-filter.dat:ADWILD")
        }
        rules += buildJsonObject {
            put("action", "hijack")
            put("qType", "1,28")
        }
        rules += buildJsonObject {
            put("action", "direct")
        }
        return buildJsonObject {
            put("protocol", "dns")
            put("tag", "dns-filter")
            put("settings", buildJsonObject {
                put("rewriteNetwork", "tcp")
                put("rewriteAddress", "1.1.1.1")
                put("rewritePort", 53)
                put("rules", JsonArray(rules))
            })
            put("streamSettings", buildJsonObject {
                put("sockopt", buildJsonObject {
                    put("dialerProxy", "proxy")
                })
            })
        }
    }

    /** Filtering-independent DNS forwarding used when the filter artifact is
     * absent or disabled. It deliberately preserves the application's chosen
     * resolver address while changing only the upstream transport: plaintext
     * UDP DNS entering the tun is carried onward as DNS-over-TCP through the
     * already selected proxy. That keeps resolution on the same transport
     * plane the tunnel verifier proves and avoids the independent UDP-over-
     * tunnel blackhole class without overriding hard-coded resolver choices. */
    private fun dnsForwardOutbound(): JsonObject = buildJsonObject {
        put("protocol", "dns")
        put("tag", "dns-forward")
        put("settings", buildJsonObject {
            put("rewriteNetwork", "tcp")
            put("rules", JsonArray(listOf(buildJsonObject {
                put("action", "direct")
            })))
        })
        put("streamSettings", buildJsonObject {
            put("sockopt", buildJsonObject {
                put("dialerProxy", "proxy")
            })
        })
    }

    private fun isAsciiLetterOrDigit(character: Char): Boolean =
        character in 'a'..'z' || character in '0'..'9'

    private fun dnsFilterBlockRule(domain: String): JsonObject = buildJsonObject {
        put("action", "return")
        put("rCode", 3)
        put("domain", JsonArray(listOf(JsonPrimitive(domain))))
    }

    private fun dnsFilterDirectRule(domain: String): JsonObject = buildJsonObject {
        put("action", "direct")
        put("domain", JsonArray(listOf(JsonPrimitive(domain))))
    }

    /** User allowlist entries are plain parent domains, not xray routing-rule
     * syntax. Explicitly prefixing with domain: keeps substring semantics out
     * of user input and gives subdomains the expected exception. */
    private fun normalizeDnsFilterAllowlistDomain(raw: String): String? {
        val atom = raw.trim().removePrefix("*.").removeSuffix(".").lowercase()
        if (atom.isEmpty() || atom.length > 253) return null
        val valid = atom.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                isAsciiLetterOrDigit(label.first()) && isAsciiLetterOrDigit(label.last()) &&
                label.all { character -> isAsciiLetterOrDigit(character) || character == '-' }
        }
        return if (valid) "domain:$atom" else null
    }

    /** Uses the server renderer's atom normalization: bare atoms are promoted
     * to domain: so they cover subdomains. Domain and geoip atoms stay in
     * separate rules because xray ANDs different condition fields inside one
     * rule; malformed atoms never reach the engine config. Exclusion mode keeps
     * the historical shape — listed atoms go direct and xray's first outbound
     * proxies everything else. Inclusion inverts both directions: listed atoms
     * go proxy and an explicit terminal catch-all sends the rest direct.
     * Android adds per-UID proxy rules for included applications before these
     * rules, so app-only inclusion does not depend on xray's default outbound
     * direction. The local-network rule heads the list so it fires before the
     * dns-filter interception pair and before every user-controlled split rule:
     * private resolver DNS needs the physical network, and other LAN traffic
     * is equally unreachable through the VPN exit. */
    private fun routingRules(
        bypassDomains: List<String>,
        mode: SplitTunnelMode,
        dnsFilter: DnsFilterConfig = DnsFilterConfig(),
    ): JsonArray {
        val domains = mutableListOf<String>()
        val ips = mutableListOf<String>()
        val atomPattern = Regex("(domain:|geosite:|geoip:|full:|keyword:)?[a-z0-9*_.-]+")
        bypassDomains.forEach { raw ->
            val atom = raw.trim().removePrefix("*.").lowercase()
            if (atom.isNotEmpty() && atom.length <= 120 && atomPattern.matches(atom)) {
                if (atom.startsWith("geoip:")) ips += atom else domains += if (atom.contains(':')) atom else "domain:$atom"
            }
        }
        val listedTarget = if (mode == SplitTunnelMode.Include) "proxy" else "direct"
        val rules = mutableListOf<JsonObject>()
        rules += buildJsonObject {
            put("type", "field")
            put("network", "tcp,udp")
            putJsonArray("ip") {
                localNetworkCidrs.forEach { add(JsonPrimitive(it)) }
            }
            put("outboundTag", "direct")
        }
        if (dnsFilter.enabled) {
            rules += buildJsonObject {
                put("type", "field")
                put("inboundTag", JsonArray(listOf(JsonPrimitive("dns-vpn"))))
                put("outboundTag", "proxy")
            }
            rules += buildJsonObject {
                put("type", "field")
                put("network", "tcp,udp")
                put("port", "53")
                put("outboundTag", "dns-filter")
            }
        } else {
            // Plain UDP/TCP DNS to public resolvers must never ride the
            // terminal direct catch-all in inclusion mode. Exclusion mode
            // already proxied it through the default outbound; making the rule
            // explicit keeps the invariant independent of split-tunnel mode and
            // lets the dedicated outbound convert upstream DNS to TCP.
            // Private-resolver DNS still matches the preceding LAN carve-out.
            rules += buildJsonObject {
                put("type", "field")
                put("network", "tcp,udp")
                put("port", "53")
                put("outboundTag", "dns-forward")
            }
        }
        if (domains.isNotEmpty()) rules += buildJsonObject {
            put("type", "field")
            put("domain", JsonArray(domains.distinct().map(::JsonPrimitive)))
            put("outboundTag", listedTarget)
        }
        if (ips.isNotEmpty()) rules += buildJsonObject {
            put("type", "field")
            put("ip", JsonArray(ips.distinct().map(::JsonPrimitive)))
            put("outboundTag", listedTarget)
        }
        if (mode == SplitTunnelMode.Include) {
            rules += buildJsonObject {
                put("type", "field")
                put("network", "tcp,udp")
                put("outboundTag", "direct")
            }
        }
        return JsonArray(rules)
    }

    private fun realityOutbound(endpoint: Endpoint): JsonObject {
        val sni = required(endpoint.sni, "sni")
        val publicKey = required(endpoint.publicKey, "public-key")
        val shortId = required(endpoint.shortId, "short-id")
        return baseVlessOutbound(endpoint, includeFlow = true) {
            put("network", "tcp")
            put("security", "reality")
            put("realitySettings", buildJsonObject {
                put("serverName", sni)
                put("fingerprint", endpoint.fingerprint?.ifBlank { null } ?: "chrome")
                put("publicKey", publicKey)
                put("shortId", shortId)
                put("spiderX", "")
            })
        }
    }

    private fun tlsOutbound(endpoint: Endpoint): JsonObject =
        baseVlessOutbound(endpoint, includeFlow = !endpoint.flow.isNullOrBlank()) {
            put("network", "tcp")
            put("security", "tls")
            put("tlsSettings", buildJsonObject {
                put("serverName", endpoint.sni?.ifBlank { null } ?: endpoint.server)
                put("fingerprint", endpoint.fingerprint?.ifBlank { null } ?: "chrome")
            })
        }

    private fun xhttpOutbound(endpoint: Endpoint): JsonObject {
        val rawPath = required(endpoint.path, "path")
        val path = if (rawPath.endsWith("/")) rawPath else "$rawPath/"
        val security = endpoint.security.lowercase()
        val explicitHost = endpoint.hostHeader?.ifBlank { null }
        val host = explicitHost
            ?: endpoint.sni?.ifBlank { null }
            ?: endpoint.server
        return baseVlessOutbound(endpoint, includeFlow = false) {
            put("network", "xhttp")
            when (security) {
                "reality" -> {
                    put("security", "reality")
                    put("realitySettings", buildJsonObject {
                        put("serverName", required(endpoint.sni, "sni"))
                        put("fingerprint", endpoint.fingerprint?.ifBlank { null } ?: "chrome")
                        put("publicKey", required(endpoint.publicKey, "public-key"))
                        put("shortId", required(endpoint.shortId, "short-id"))
                        put("spiderX", endpoint.spiderX.orEmpty())
                    })
                }
                "tls" -> {
                    put("security", "tls")
                    put("tlsSettings", buildJsonObject {
                        put("serverName", endpoint.sni?.ifBlank { null } ?: host)
                        put("fingerprint", endpoint.fingerprint?.ifBlank { null } ?: "chrome")
                    })
                }
                else -> throw IllegalArgumentException("unsupported xhttp security")
            }
            put("xhttpSettings", buildJsonObject {
                put("path", path)
                // Upstream xhttp guidance is to fill only path for direct
                // TLS/Reality. When the share link carries no host parameter,
                // xray itself falls back through serverName and then address.
                // CDN fallback links do carry host explicitly and must keep it.
                if (security == "reality") {
                    explicitHost?.let { put("host", it) }
                } else {
                    put("host", host)
                }
            })
        }
    }

    private fun baseVlessOutbound(
        endpoint: Endpoint,
        includeFlow: Boolean,
        streamSettings: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("protocol", "vless")
        put("tag", "proxy")
        put("settings", buildJsonObject {
            putJsonArray("vnext") {
                add(buildJsonObject {
                    put("address", endpoint.server)
                    put("port", endpoint.port)
                    putJsonArray("users") {
                        add(buildJsonObject {
                            put("id", endpoint.uuid)
                            put("encryption", "none")
                            if (includeFlow && !endpoint.flow.isNullOrBlank()) {
                                put("flow", endpoint.flow)
                                put("security", "auto")
                            }
                        })
                    }
                })
            }
        })
        put("streamSettings", buildJsonObject(streamSettings))
    }

    private fun required(value: String?, field: String): String =
        value?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("endpoint missing $field")

    private fun tunInbound(input: JsonObject): JsonObject {
        val firstInbound = (input["inbounds"] as? JsonArray)?.firstOrNull() as? JsonObject
        val sniffing = firstInbound?.get("sniffing") as? JsonObject ?: buildJsonObject {
            put("enabled", true)
            put("destOverride", JsonArray(listOf(JsonPrimitive("http"), JsonPrimitive("tls"), JsonPrimitive("quic"))))
        }
        val hardenedSniffing = sniffing.toMutableMap()
        hardenedSniffing["routeOnly"] = JsonPrimitive(true)
        return buildJsonObject {
            put("tag", "tun-in")
            put("protocol", "tun")
            put("settings", buildJsonObject {
                put("name", "xray_tun")
                put("mtu", 1500)
            })
            put("sniffing", JsonObject(hardenedSniffing))
        }
    }
}
