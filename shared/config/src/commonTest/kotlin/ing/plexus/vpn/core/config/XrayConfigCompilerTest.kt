package ing.plexus.vpn.core.config

import ing.plexus.vpn.core.domain.DnsFilterConfig
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class XrayConfigCompilerTest {
    @Test
    fun replacesInboundsAndInjectsTheTunFd() {
        val input = """{"env":{"XRAY_TUN_FD":"stale","other":"keep"},"inbounds":[{"protocol":"socks","sniffing":{"enabled":true}}],"outbounds":[]}"""
        val output = XrayConfigCompiler.androidTunConfig(input, 42)
        val root = Json.parseToJsonElement(output).jsonObject
        assertEquals("42", root.getValue("env").jsonObject.getValue("xray.tun.fd").jsonPrimitive.content)
        assertFalse(root.getValue("env").jsonObject.containsKey("XRAY_TUN_FD"))
        assertEquals("keep", root.getValue("env").jsonObject.getValue("other").jsonPrimitive.content)
        val inbound = root.getValue("inbounds").jsonArray.single().jsonObject
        assertEquals("tun", inbound.getValue("protocol").jsonPrimitive.content)
        assertEquals("tun-in", inbound.getValue("tag").jsonPrimitive.content)
        assertEquals(true, inbound.getValue("sniffing").jsonObject.getValue("routeOnly").jsonPrimitive.content.toBoolean())
        val blockOutbound = root.getValue("outbounds").jsonArray.single().jsonObject
        assertEquals("blackhole", blockOutbound.getValue("protocol").jsonPrimitive.content)
        assertEquals("block", blockOutbound.getValue("tag").jsonPrimitive.content)
        val unknownOwnerRule = root.getValue("routing").jsonObject.getValue("rules").jsonArray.first().jsonObject
        assertEquals("block", unknownOwnerRule.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("-1", unknownOwnerRule.getValue("process").jsonArray.single().jsonPrimitive.content)
        val log = root.getValue("log").jsonObject
        assertEquals("none", log.getValue("access").jsonPrimitive.content)
        assertEquals(false, log.getValue("dnsLog").jsonPrimitive.content.toBoolean())
        assertFalse(log.containsKey("loglevel"))
    }

    @Test
    fun compilesRealityEndpointIntoDesktopClientShape() {
        val endpoint = Endpoint(
            id = "endpoint",
            title = "Finland",
            protocol = TransportProtocol.VlessReality,
            server = "vpn.example",
            port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = "reality",
            transport = "tcp",
            sni = "mirror.example",
            flow = "xtls-rprx-vision",
            publicKey = "public-key",
            shortId = "short-id",
            fingerprint = "chrome",
        )

        val root = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(endpoint)).jsonObject
        val proxy = root.getValue("outbounds").jsonArray.first().jsonObject
        assertEquals("vless", proxy.getValue("protocol").jsonPrimitive.content)
        val settings = proxy.getValue("settings").jsonObject
        assertFalse(settings.containsKey("vnext"), "legacy nested outbound format is removed upstream")
        assertEquals("vpn.example", settings.getValue("address").jsonPrimitive.content)
        assertEquals("8443", settings.getValue("port").jsonPrimitive.content)
        assertEquals("11111111-2222-3333-4444-555555555555", settings.getValue("id").jsonPrimitive.content)
        assertEquals("xtls-rprx-vision", settings.getValue("flow").jsonPrimitive.content)
        val reality = proxy.getValue("streamSettings").jsonObject.getValue("realitySettings").jsonObject
        assertEquals("mirror.example", reality.getValue("serverName").jsonPrimitive.content)
        assertEquals("public-key", reality.getValue("publicKey").jsonPrimitive.content)
        assertEquals("short-id", reality.getValue("shortId").jsonPrimitive.content)
    }

    @Test
    fun compilesXhttpEndpointWithoutVisionFlow() {
        val endpoint = Endpoint(
            id = "endpoint",
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "cdn.example",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = "tls",
            transport = "xhttp",
            sni = "cdn.example",
            path = "/secret",
            hostHeader = "cdn.example",
            fingerprint = "chrome",
        )

        val root = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(endpoint)).jsonObject
        val proxy = root.getValue("outbounds").jsonArray.first().jsonObject
        val settings = proxy.getValue("settings").jsonObject
        assertFalse(settings.containsKey("vnext"), "legacy nested outbound format is removed upstream")
        assertFalse(settings.containsKey("flow"))
        val stream = proxy.getValue("streamSettings").jsonObject
        assertEquals("xhttp", stream.getValue("network").jsonPrimitive.content)
        val xhttp = stream.getValue("xhttpSettings").jsonObject
        assertEquals("/secret/", xhttp.getValue("path").jsonPrimitive.content)
        assertEquals("cdn.example", xhttp.getValue("host").jsonPrimitive.content)
    }

    @Test
    fun compilesXhttpRealityEndpointWithRealitySettings() {
        val endpoint = Endpoint(
            id = "endpoint",
            title = "Finland",
            protocol = TransportProtocol.VlessXhttp,
            server = "edge.example",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = "reality",
            transport = "xhttp",
            sni = "cover.example",
            publicKey = "public-key",
            shortId = "short-id",
            spiderX = "/assets/spider",
            fingerprint = "firefox",
            path = "/assets/api/v2/",
        )

        val root = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(endpoint)).jsonObject
        val proxy = root.getValue("outbounds").jsonArray.first().jsonObject
        val settings = proxy.getValue("settings").jsonObject
        assertFalse(settings.containsKey("vnext"), "legacy nested outbound format is removed upstream")
        assertFalse(settings.containsKey("flow"), "xtls-rprx-vision does not apply to xhttp")
        assertFalse(proxy.containsKey("mux"), "xhttp must not enable mux.cool")
        val stream = proxy.getValue("streamSettings").jsonObject
        assertEquals("xhttp", stream.getValue("network").jsonPrimitive.content)
        assertEquals("reality", stream.getValue("security").jsonPrimitive.content)
        assertFalse(stream.containsKey("tlsSettings"))
        val reality = stream.getValue("realitySettings").jsonObject
        assertEquals("cover.example", reality.getValue("serverName").jsonPrimitive.content)
        assertEquals("firefox", reality.getValue("fingerprint").jsonPrimitive.content)
        assertEquals("public-key", reality.getValue("publicKey").jsonPrimitive.content)
        assertEquals("short-id", reality.getValue("shortId").jsonPrimitive.content)
        assertEquals("/assets/spider", reality.getValue("spiderX").jsonPrimitive.content)
        val xhttp = stream.getValue("xhttpSettings").jsonObject
        assertEquals("/assets/api/v2/", xhttp.getValue("path").jsonPrimitive.content)
        assertFalse(xhttp.containsKey("host"), "direct xhttp-reality should rely on serverName fallback")
    }

    @Test
    fun fingerprintFromEndpointReachesEveryTransportSecurityBranch() {
        fun endpoint(protocol: TransportProtocol, security: String, transport: String) = Endpoint(
            id = "endpoint-$transport-$security",
            title = "Finland",
            protocol = protocol,
            server = "edge.example",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = security,
            transport = transport,
            sni = "cover.example",
            publicKey = "public-key",
            shortId = "short-id",
            fingerprint = "firefox",
            path = if (transport == "xhttp") "/assets/api/v2/" else null,
        )

        val endpoints = listOf(
            endpoint(TransportProtocol.VlessReality, "reality", "tcp"),
            endpoint(TransportProtocol.VlessTls, "tls", "tcp"),
            endpoint(TransportProtocol.VlessXhttp, "tls", "xhttp"),
            endpoint(TransportProtocol.VlessXhttp, "reality", "xhttp"),
        )
        for (item in endpoints) {
            val proxy = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(item))
                .jsonObject.getValue("outbounds").jsonArray.first().jsonObject
            val stream = proxy.getValue("streamSettings").jsonObject
            val settingsKey = if (item.security == "reality") "realitySettings" else "tlsSettings"
            assertEquals(
                "firefox",
                stream.getValue(settingsKey).jsonObject.getValue("fingerprint").jsonPrimitive.content,
                "${item.transport}/${item.security} must honor the link fingerprint",
            )
        }
    }

    @Test
    fun compilesBypassDomainsIntoDirectRules() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(endpoint, listOf("ru", "userapi.com", "geoip:private")),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertFalse(rules[0].jsonObject.containsKey("port"))
        val dnsRule = rules[1].jsonObject
        assertEquals("dns-forward", dnsRule.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", dnsRule.getValue("port").jsonPrimitive.content)
        val domainRule = rules[2].jsonObject
        assertEquals("direct", domainRule.getValue("outboundTag").jsonPrimitive.content)
        assertEquals(
            listOf("domain:ru", "domain:userapi.com"),
            domainRule.getValue("domain").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("geoip:private", rules[3].jsonObject.getValue("ip").jsonArray.single().jsonPrimitive.content)

        val androidRoot = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(XrayConfigCompiler.clientConfig(endpoint, listOf("ru", "userapi.com", "geoip:private")), 42),
        ).jsonObject
        val androidRules = androidRoot.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("block", androidRules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", androidRules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun inclusionModeInvertsDomainRulesAndAddsTerminalDirectCatchAll() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(
                endpoint,
                listOf("example.com", "geoip:private"),
                splitTunnelMode = SplitTunnelMode.Include,
            ),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("direct", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        val plaintextDns = rules[1].jsonObject
        assertEquals("dns-forward", plaintextDns.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", plaintextDns.getValue("port").jsonPrimitive.content)
        assertEquals("proxy", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("proxy", rules[3].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        val terminal = rules[4].jsonObject
        assertEquals("direct", terminal.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("tcp,udp", terminal.getValue("network").jsonPrimitive.content)
        assertFalse(terminal.containsKey("port"))

        val androidRoot = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(
                XrayConfigCompiler.clientConfig(
                    endpoint,
                    listOf("example.com"),
                    splitTunnelMode = SplitTunnelMode.Include,
                ),
                42,
                blockedProcessUids = setOf(10123),
            ),
        ).jsonObject
        val androidRules = androidRoot.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("block", androidRules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("block", androidRules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", androidRules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-forward", androidRules[3].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", androidRules[3].jsonObject.getValue("port").jsonPrimitive.content)
        assertEquals("proxy", androidRules[4].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", androidRules[5].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun inclusionAppOwnerRulePrecedesDomainAndTerminalRules() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(
                XrayConfigCompiler.clientConfig(
                    endpoint,
                    listOf("example.com"),
                    splitTunnelMode = SplitTunnelMode.Include,
                ),
                42,
                proxiedProcessUids = setOf(10123, 10042),
            ),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("block", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-forward", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", rules[2].jsonObject.getValue("port").jsonPrimitive.content)
        val appRule = rules[3].jsonObject
        assertEquals("proxy", appRule.getValue("outboundTag").jsonPrimitive.content)
        assertEquals(
            listOf("10042", "10123"),
            appRule.getValue("process").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("proxy", rules[4].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules[5].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun vkturnInclusionKeepsProxyRulesWhenBypassSuppressionIsActive() {
        val endpoint = Endpoint(
            id = "moscow:vkturn",
            title = "Moscow",
            protocol = TransportProtocol.AmneziaWg,
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(
                endpoint,
                socksPort = 47818,
                bypassDomains = listOf("example.com"),
                suppressBypass = true,
                splitTunnelMode = SplitTunnelMode.Include,
            ),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("proxy", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules[3].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun compilesVkturnConfigWithLoopbackSocksOutbound() {
        val endpoint = Endpoint(
            id = "moscow:vkturn",
            title = "Moscow",
            protocol = TransportProtocol.AmneziaWg,
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(endpoint, socksPort = 47818, bypassDomains = listOf("ru", "geoip:private")),
        ).jsonObject
        val outbounds = root.getValue("outbounds").jsonArray
        val proxy = outbounds[0].jsonObject
        assertEquals("socks", proxy.getValue("protocol").jsonPrimitive.content)
        assertEquals("proxy", proxy.getValue("tag").jsonPrimitive.content)
        val socksSettings = proxy.getValue("settings").jsonObject
        assertFalse(socksSettings.containsKey("servers"), "legacy nested outbound format is removed upstream")
        assertEquals("127.0.0.1", socksSettings.getValue("address").jsonPrimitive.content)
        assertEquals("47818", socksSettings.getValue("port").jsonPrimitive.content)
        assertEquals("freedom", outbounds[2].jsonObject.getValue("protocol").jsonPrimitive.content)
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("direct", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-forward", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", rules[1].jsonObject.getValue("port").jsonPrimitive.content)
        assertEquals("direct", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules[3].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        // No server material beyond loopback may appear anywhere in the config.
        assertFalse(root.toString().contains("vless"))
        assertFalse(root.toString().contains("reality"))
    }

    @Test
    fun vkturnSuppressBypassDropsOnlyInternetDirectRoutingRules() {
        val endpoint = Endpoint(
            id = "moscow:vkturn",
            title = "Moscow",
            protocol = TransportProtocol.AmneziaWg,
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(
                endpoint,
                socksPort = 47818,
                bypassDomains = listOf("ru", "geoip:private"),
                suppressBypass = true,
            ),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals(2, rules.size)
        assertEquals("direct", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(rules[0].jsonObject.containsKey("domain"))
        assertEquals("dns-forward", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", rules[1].jsonObject.getValue("port").jsonPrimitive.content)
        // The freedom outbound itself stays identical to normal mode.
        val outbounds = root.getValue("outbounds").jsonArray
        assertEquals("freedom", outbounds[2].jsonObject.getValue("protocol").jsonPrimitive.content)

        val androidRoot = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(
                XrayConfigCompiler.vkturnClientConfig(
                    endpoint,
                    socksPort = 47818,
                    bypassDomains = listOf("ru"),
                    suppressBypass = true,
                ),
                42,
            ),
        ).jsonObject
        val androidRules = androidRoot.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("block", androidRules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        val androidDirectRules = androidRules.filter {
            it.jsonObject["outboundTag"]?.jsonPrimitive?.content == "direct"
        }
        assertEquals(1, androidDirectRules.size)
        assertFalse(androidDirectRules.single().jsonObject.containsKey("domain"))
    }

    @Test
    fun vkturnConfigRejectsOutOfRangeSocksPort() {
        val endpoint = Endpoint(
            id = "moscow:vkturn",
            title = "Moscow",
            protocol = TransportProtocol.AmneziaWg,
        )
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            XrayConfigCompiler.vkturnClientConfig(endpoint, socksPort = 0)
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            XrayConfigCompiler.vkturnClientConfig(endpoint, socksPort = 65536)
        }
    }

    @Test
    fun insertsNightBlockedOwnerRuleAfterInvalidOwnerRule() {
        val input = """{"inbounds":[{"protocol":"socks"}],"outbounds":[],"routing":{"rules":[{"type":"field","domain":["domain:example.test"],"outboundTag":"direct"}]}}"""
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(input, 42, blockedProcessUids = setOf(10123, 10042)),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("-1", rules[0].jsonObject.getValue("process").jsonArray.single().jsonPrimitive.content)
        assertEquals(
            listOf("10042", "10123"),
            rules[1].jsonObject.getValue("process").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("block", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun compilesDnsFilterResolverOutboundAndRuleOrder() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(
                endpoint,
                bypassDomains = listOf("example.org"),
                dnsFilter = DnsFilterConfig(
                    enabled = true,
                    allowlist = listOf("Allowed.Example", "*.bad-input", "bad..input", "-bad.example", "παράδειγμα.example", "allowed.example"),
                ),
            ),
        ).jsonObject

        val dns = root.getValue("dns").jsonObject
        assertEquals("dns-vpn", dns.getValue("tag").jsonPrimitive.content)
        assertEquals(
            listOf("tcp://1.1.1.1", "tcp://1.0.0.1"),
            dns.getValue("servers").jsonArray.map { it.jsonPrimitive.content },
        )

        val outbounds = root.getValue("outbounds").jsonArray
        val dnsOutbound = outbounds[1].jsonObject
        assertEquals("dns", dnsOutbound.getValue("protocol").jsonPrimitive.content)
        assertEquals("dns-filter", dnsOutbound.getValue("tag").jsonPrimitive.content)
        assertEquals(
            "proxy",
            dnsOutbound.getValue("streamSettings").jsonObject
                .getValue("sockopt").jsonObject
                .getValue("dialerProxy").jsonPrimitive.content,
        )
        val dnsSettings = dnsOutbound.getValue("settings").jsonObject
        assertEquals("tcp", dnsSettings.getValue("rewriteNetwork").jsonPrimitive.content)
        assertEquals("1.1.1.1", dnsSettings.getValue("rewriteAddress").jsonPrimitive.content)
        assertEquals("53", dnsSettings.getValue("rewritePort").jsonPrimitive.content)
        val filterRules = dnsSettings.getValue("rules").jsonArray
        assertEquals("direct", filterRules[0].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals(
            listOf("domain:allowed.example", "domain:bad-input"),
            filterRules[0].jsonObject.getValue("domain").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("return", filterRules[1].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("3", filterRules[1].jsonObject.getValue("rCode").jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:ADTRACK", filterRules[1].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:THREAT", filterRules[2].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("direct", filterRules[3].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:ADEX", filterRules[3].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("return", filterRules[4].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:ADWILD", filterRules[4].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("hijack", filterRules[5].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("1,28", filterRules[5].jsonObject.getValue("qType").jsonPrimitive.content)
        assertEquals("direct", filterRules[6].jsonObject.getValue("action").jsonPrimitive.content)

        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals("direct", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(rules[0].jsonObject.containsKey("port"))
        assertEquals("proxy", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-vpn", rules[1].jsonObject.getValue("inboundTag").jsonArray.single().jsonPrimitive.content)
        assertEquals("dns-filter", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", rules[2].jsonObject.getValue("port").jsonPrimitive.content)
        assertEquals("direct", rules[3].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun localNetworkTrafficGoesDirectAheadOfTunnelInterception() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(endpoint, dnsFilter = DnsFilterConfig(enabled = true)),
        ).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        val localRule = rules[0].jsonObject
        assertEquals("direct", localRule.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(localRule.containsKey("port"))
        assertEquals("tcp,udp", localRule.getValue("network").jsonPrimitive.content)
        assertEquals(
            listOf(
                "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10",
                "169.254.0.0/16", "127.0.0.0/8", "255.255.255.255/32", "224.0.0.0/4",
                "::1/128", "fc00::/7", "fe80::/10", "ff00::/8",
            ),
            localRule.getValue("ip").jsonArray.map { it.jsonPrimitive.content },
        )
        // Local destinations, including carrier/home private resolvers, cannot be
        // reached through the consumer VPN exit, so the rule must fire before the
        // dns-filter interception pair and before user split rules.
        assertEquals("proxy", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-filter", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun localNetworkTrafficGoesDirectWhenFilterDisabled() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(endpoint)).jsonObject
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        val first = rules[0].jsonObject
        assertEquals("direct", first.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(first.containsKey("port"))
    }

    @Test
    fun vkturnKeepsLocalNetworkDirectEvenWhenBypassIsSuppressed() {
        val endpoint = Endpoint(
            id = "moscow:vkturn",
            title = "Moscow",
            protocol = TransportProtocol.AmneziaWg,
        )
        val normal = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(endpoint, socksPort = 47818),
        ).jsonObject
        val first = normal.getValue("routing").jsonObject.getValue("rules").jsonArray[0].jsonObject
        assertEquals("direct", first.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(first.containsKey("port"))

        val suppressed = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(endpoint, socksPort = 47818, suppressBypass = true),
        ).jsonObject
        val suppressedRules = suppressed.getValue("routing").jsonObject.getValue("rules").jsonArray
        assertEquals(2, suppressedRules.size)
        assertEquals("direct", suppressedRules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertFalse(suppressedRules[0].jsonObject.containsKey("port"))
        assertEquals("dns-forward", suppressedRules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("53", suppressedRules[1].jsonObject.getValue("port").jsonPrimitive.content)
    }

    @Test
    fun dnsInterceptionStaysBehindSecurityBlocksAndBeforeInclusionCapture() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.androidTunConfig(
                XrayConfigCompiler.clientConfig(
                    endpoint,
                    bypassDomains = listOf("example.org"),
                    splitTunnelMode = SplitTunnelMode.Include,
                    dnsFilter = DnsFilterConfig(enabled = true),
                ),
                42,
                blockedProcessUids = setOf(10123),
                proxiedProcessUids = setOf(10042),
                dnsFilterAssetDir = "/data/user/0/app/files/dns-filter",
            ),
        ).jsonObject
        assertEquals(
            "/data/user/0/app/files/dns-filter",
            root.getValue("env").jsonObject.getValue("xray.location.asset").jsonPrimitive.content,
        )
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray
        val tags = rules.map { it.jsonObject.getValue("outboundTag").jsonPrimitive.content }
        assertEquals(listOf("block", "block", "direct", "proxy", "dns-filter", "proxy", "proxy", "direct"), tags)
        assertEquals("dns-vpn", rules[3].jsonObject.getValue("inboundTag").jsonArray.single().jsonPrimitive.content)
        assertEquals("53", rules[4].jsonObject.getValue("port").jsonPrimitive.content)
        assertEquals("tcp,udp", rules[4].jsonObject.getValue("network").jsonPrimitive.content)
        assertEquals("10042", rules[5].jsonObject.getValue("process").jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun dnsFilterCategoryTogglesControlOnlyTheirBlockRules() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(
                endpoint,
                dnsFilter = DnsFilterConfig(enabled = true, blockAdsTrackers = false, blockThreats = true),
            ),
        ).jsonObject
        val filterRules = root.getValue("outbounds").jsonArray[1].jsonObject
            .getValue("settings").jsonObject.getValue("rules").jsonArray

        assertEquals(3, filterRules.size)
        assertEquals("ext:plexus-filter.dat:THREAT", filterRules[0].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("hijack", filterRules[1].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("direct", filterRules[2].jsonObject.getValue("action").jsonPrimitive.content)
    }

    @Test
    fun dnsFilterAdRulesKeepScopedExceptionOrderWhenThreatsAreDisabled() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.clientConfig(
                endpoint,
                dnsFilter = DnsFilterConfig(enabled = true, blockAdsTrackers = true, blockThreats = false),
            ),
        ).jsonObject
        val filterRules = root.getValue("outbounds").jsonArray[1].jsonObject
            .getValue("settings").jsonObject.getValue("rules").jsonArray

        assertEquals(5, filterRules.size)
        assertEquals("ext:plexus-filter.dat:ADTRACK", filterRules[0].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("direct", filterRules[1].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:ADEX", filterRules[1].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("return", filterRules[2].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("ext:plexus-filter.dat:ADWILD", filterRules[2].jsonObject.getValue("domain").jsonArray.single().jsonPrimitive.content)
        assertEquals("hijack", filterRules[3].jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals("direct", filterRules[4].jsonObject.getValue("action").jsonPrimitive.content)
    }

    @Test
    fun vkturnConfigCompilesSameDnsFilteringShape() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.AmneziaWg,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
        )
        val root = Json.parseToJsonElement(
            XrayConfigCompiler.vkturnClientConfig(
                endpoint,
                socksPort = 18080,
                splitTunnelMode = SplitTunnelMode.Include,
                dnsFilter = DnsFilterConfig(enabled = true),
            ),
        ).jsonObject
        val outbounds = root.getValue("outbounds").jsonArray
        val rules = root.getValue("routing").jsonObject.getValue("rules").jsonArray

        assertEquals("socks", outbounds[0].jsonObject.getValue("protocol").jsonPrimitive.content)
        assertEquals("dns", outbounds[1].jsonObject.getValue("protocol").jsonPrimitive.content)
        assertEquals("direct", rules[0].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("proxy", rules[1].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("dns-filter", rules[2].jsonObject.getValue("outboundTag").jsonPrimitive.content)
        assertEquals("direct", rules.last().jsonObject.getValue("outboundTag").jsonPrimitive.content)
    }

    @Test
    fun disabledDnsFilterOmitsOnlyTheFilterArtifacts() {
        val endpoint = Endpoint(
            id = "endpoint", title = "Finland", protocol = TransportProtocol.VlessReality,
            server = "vpn.example", port = 8443,
            uuid = "11111111-2222-3333-4444-555555555555", security = "reality", transport = "tcp",
            sni = "mirror.example", flow = "xtls-rprx-vision", publicKey = "public-key", shortId = "short-id",
        )
        val root = Json.parseToJsonElement(XrayConfigCompiler.clientConfig(endpoint)).jsonObject

        assertFalse(root.containsKey("dns"))
        val outbounds = root.getValue("outbounds").jsonArray
        assertFalse(outbounds.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "dns-filter" })
        val forward = outbounds.single { it.jsonObject["tag"]?.jsonPrimitive?.content == "dns-forward" }.jsonObject
        val forwardSettings = forward.getValue("settings").jsonObject
        assertEquals("tcp", forwardSettings.getValue("rewriteNetwork").jsonPrimitive.content)
        assertFalse(forwardSettings.containsKey("rewriteAddress"))
        assertEquals("direct", forwardSettings.getValue("rules").jsonArray.single().jsonObject.getValue("action").jsonPrimitive.content)
        assertEquals(
            "proxy",
            forward.getValue("streamSettings").jsonObject
                .getValue("sockopt").jsonObject
                .getValue("dialerProxy").jsonPrimitive.content,
        )
        assertFalse(root.getValue("routing").jsonObject.getValue("rules").jsonArray.any {
            it.jsonObject["outboundTag"]?.jsonPrimitive?.content == "dns-filter"
        })
        assertTrue(root.getValue("routing").jsonObject.getValue("rules").jsonArray.any {
            it.jsonObject["outboundTag"]?.jsonPrimitive?.content == "dns-forward" &&
                it.jsonObject["port"]?.jsonPrimitive?.content == "53"
        })
    }

}
