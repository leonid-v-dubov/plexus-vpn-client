package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class LegacySubscriptionParserTest {
    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val realityLink = "vless://$uuid@vpn.example:8443" +
        "?security=reality&encryption=none&pbk=pubKey&fp=chrome&sni=mirror.hetzner.de" +
        "&sid=ab12&flow=xtls-rprx-vision&type=tcp&packetEncoding=xudp" +
        "#Plexus%20Finland%20%C2%B7%20Pixel"
    private val xhttpLink = "vless://$uuid@cdn.example:443" +
        "?security=tls&encryption=none&type=xhttp&path=%2Fxh-secret%2F" +
        "&host=cdn.example&sni=cdn.example&fp=chrome#Plexus%20Finland%20%C2%B7%20Pixel"
    private val xhttpRealityLink = "vless://$uuid@edge.example:443" +
        "?security=reality&encryption=none&type=xhttp&path=%2Fassets%2Fapi%2Fv2%2F" +
        "&host=cover.example&sni=cover.example&pbk=pubKey&sid=ab12" +
        "&spx=%2Fassets%2Fspider&fp=firefox#Plexus%20Finland%20%C2%B7%20Pixel"

    @Test
    fun relayExitLanesDifferingOnlyByPortStayDistinctEndpoints() {
        val mainLane = realityLink.replace("vpn.example:8443", "relay.example:443")
            .substringBefore('#') + "&plexus-route=reality-msk#Plexus%20Helsinki"
        val deLane = mainLane.replace("relay.example:443", "relay.example:8443")
            .replace("plexus-route=reality-msk", "plexus-route=reality-msk-de")
            .replace("Plexus%20Helsinki", "Plexus%20Nuremberg")
        val result = LegacySubscriptionParser.parseEndpoints("$mainLane\n$deLane\n")
        val success = assertIs<SubscriptionParseResult.Success>(result)
        assertEquals(2, success.endpoints.size)
        assertTrue(success.endpoints.any { it.routeId == "reality-msk" })
        assertTrue(success.endpoints.any { it.routeId == "reality-msk-de" })
    }

    @Test
    fun throttleLanePortMoveKeepsEndpointIdStable() {
        val fast = realityLink.substringBefore('#') + "&plexus-route=reality-msk#Plexus%20Helsinki"
        val slow = fast.replace("vpn.example:8443", "vpn.example:9443")
        val fastParsed = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(fast))
        val slowParsed = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(slow))
        assertEquals(fastParsed.endpoints.single().id, slowParsed.endpoints.single().id)
    }

    @Test
    fun decodesBase64ShareLinkBody() {
        val raw = "$realityLink\n$xhttpLink\n"
        val encoded = Base64.encode(raw.encodeToByteArray())
        assertEquals(listOf(realityLink, xhttpLink), LegacySubscriptionParser.shareLinks(encoded))
    }

    @Test
    fun decodesUnpaddedUrlSafeAndWrappedBase64() {
        val raw = "$realityLink\n"
        val encoded = Base64.UrlSafe.encode(raw.encodeToByteArray()).trimEnd('=')
        val wrapped = encoded.chunked(17).joinToString("\n")
        assertEquals(listOf(realityLink), LegacySubscriptionParser.shareLinks(wrapped))
    }

    @Test
    fun parsesRealityEndpointIntoTypedFields() {
        val result = LegacySubscriptionParser.parseEndpoints(realityLink)
        val success = assertIs<SubscriptionParseResult.Success>(result)
        val endpoint = success.endpoints.single()
        assertEquals(TransportProtocol.VlessReality, endpoint.protocol)
        assertEquals("vpn.example", endpoint.server)
        assertEquals(8443, endpoint.port)
        assertEquals(uuid, endpoint.uuid)
        assertEquals("mirror.hetzner.de", endpoint.sni)
        assertEquals("xtls-rprx-vision", endpoint.flow)
        assertEquals("pubKey", endpoint.publicKey)
        assertEquals("ab12", endpoint.shortId)
        assertEquals("tcp", endpoint.transport)
        assertEquals("Finland", endpoint.title)
        assertTrue(endpoint.id.startsWith("vless-"))
    }

    @Test
    fun parsesXhttpEndpointIntoTypedFields() {
        val result = LegacySubscriptionParser.parseEndpoints(xhttpLink)
        val success = assertIs<SubscriptionParseResult.Success>(result)
        val endpoint = success.endpoints.single()
        assertEquals(TransportProtocol.VlessXhttp, endpoint.protocol)
        assertEquals("cdn.example", endpoint.server)
        assertEquals(443, endpoint.port)
        assertEquals("/xh-secret/", endpoint.path)
        assertEquals("cdn.example", endpoint.hostHeader)
        assertEquals("xhttp", endpoint.transport)
    }

    @Test
    fun parsesXhttpRealityEndpointWithRealityParametersIntact() {
        val result = LegacySubscriptionParser.parseEndpoints(xhttpRealityLink)
        val success = assertIs<SubscriptionParseResult.Success>(result)
        val endpoint = success.endpoints.single()
        assertEquals(TransportProtocol.VlessXhttp, endpoint.protocol)
        assertEquals("reality", endpoint.security)
        assertEquals("xhttp", endpoint.transport)
        assertEquals("edge.example", endpoint.server)
        assertEquals(443, endpoint.port)
        assertEquals("/assets/api/v2/", endpoint.path)
        assertEquals("cover.example", endpoint.hostHeader)
        assertEquals("cover.example", endpoint.sni)
        assertEquals("pubKey", endpoint.publicKey)
        assertEquals("ab12", endpoint.shortId)
        assertEquals("/assets/spider", endpoint.spiderX)
        assertEquals("firefox", endpoint.fingerprint)
        assertEquals(EndpointRouteClass.Direct, endpoint.routeClass)
    }

    @Test
    fun spiderXAlsoSurvivesTheLongQueryKey() {
        val link = xhttpRealityLink.replace("spx=%2Fassets%2Fspider", "spiderX=%2Fassets%2Flong")
        val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(link))
        assertEquals("/assets/long", success.endpoints.single().spiderX)
    }

    @Test
    fun xhttpRealityRelayClassificationUsesExplicitMarkers() {
        val byRouteHint = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(
                xhttpRealityLink.substringBefore('#') + "&plexus-route=xhttp-reality-msk2#Plexus%20Finland",
            ),
        ).endpoints.single()
        assertEquals(EndpointRouteClass.MskRelay, byRouteHint.routeClass)
        assertEquals("xhttp-reality-msk2", byRouteHint.routeId)

        val byEntryCountry = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(
                xhttpRealityLink.substringBefore('#') + "&plexus-geo=ru#Plexus%20Finland",
            ),
        ).endpoints.single()
        assertEquals(EndpointRouteClass.MskRelay, byEntryCountry.routeClass)
        assertEquals("ru", byEntryCountry.entryCountry)
    }

    @Test
    fun spiderXDoesNotResetEndpointIdentity() {
        val first = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(xhttpRealityLink),
        ).endpoints.single()
        val second = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(
                xhttpRealityLink.replace("spx=%2Fassets%2Fspider", "spx=%2Fassets%2Fother"),
            ),
        ).endpoints.single()
        assertEquals(first.id, second.id)
        assertEquals("/assets/other", second.spiderX)
    }

    @Test
    fun legacyEndpointIdRemainsByteStable() {
        val endpoint = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(realityLink),
        ).endpoints.single()
        assertEquals("vless-64ae50fa21ab794f", endpoint.id)
    }

    @Test
    fun unsupportedTransportSecurityCombinationsStayUnsupported() {
        val cases = listOf(
            "type=ws&security=reality",
            "type=grpc&security=tls",
            "type=xhttp&security=none",
            "type=tcp&security=none",
        )
        for (query in cases) {
            val link = "vless://$uuid@edge.example:443?$query&path=%2F#Plexus%20Finland"
            val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(link))
            assertEquals(TransportProtocol.Unsupported, success.endpoints.single().protocol, query)
        }
    }

    @Test
    fun endpointIdSurvivesThrottleLanePortChange() {
        val fastLane = realityLink
        val slowLane = realityLink.replace("@vpn.example:8443", "@vpn.example:9443")
        val fast = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(fastLane),
        ).endpoints.single()
        val slow = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(slowLane),
        ).endpoints.single()
        assertEquals(8443, fast.port)
        assertEquals(9443, slow.port)
        assertEquals(fast.id, slow.id)
    }

    @Test
    fun distinctHostsStillProduceDistinctIds() {
        val otherHost = realityLink.replace("@vpn.example:8443", "@relay.example:8443")
        val first = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(realityLink),
        ).endpoints.single()
        val second = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(otherHost),
        ).endpoints.single()
        assertTrue(first.id != second.id)
    }

    @Test
    fun stripsInternalRelayMechanicsFromLegacyFallbackTitles() {
        val internal = realityLink.substringBefore('#') + "#plexus-vless-msk-exit-phone_1"
        val result = LegacySubscriptionParser.parseEndpoints(internal)
        val success = assertIs<SubscriptionParseResult.Success>(result)
        assertEquals("Moscow", success.endpoints.single().title)
    }

    @Test
    fun serverRouteHintsClassifyHiddenTransportRoles() {
        fun routeClass(link: String) = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(link),
        ).endpoints.single().routeClass

        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        assertEquals(
            EndpointRouteClass.Direct,
            routeClass(base + "&plexus-route=reality#Plexus%20Finland"),
        )
        assertEquals(
            EndpointRouteClass.Direct,
            routeClass(base + "&plexus-route=reality-ru#Plexus%20Finland"),
        )
        assertEquals(
            EndpointRouteClass.Direct,
            routeClass(base + "&plexus-route=reality-v6#Plexus%20Finland"),
        )
        assertEquals(
            EndpointRouteClass.MskRelay,
            routeClass(base + "&plexus-route=reality-msk2#Plexus%20Finland"),
        )
        assertEquals(
            EndpointRouteClass.XhttpFallback,
            routeClass(xhttpLink.substringBefore('#') + "&plexus-route=xhttp#Plexus%20Finland"),
        )
    }

    @Test
    fun serverRouteHintIsPreservedAsEndpointRouteId() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(base + "&plexus-route=reality-ru#Plexus%20Finland"),
        )
        assertEquals("reality-ru", success.endpoints.single().routeId)
    }

    @Test
    fun serverPriorityHintIsPreservedAsEndpointRoutePriority() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(base + "&plexus-prio=80#Plexus%20Finland"),
        )
        assertEquals(80, success.endpoints.single().routePriority)
    }

    @Test
    fun laneQualityMarkersAreParsedFromTheShareLink() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(base + "&plexus-lane-ms=187&plexus-lane-connect-ms=61&plexus-lane-down=1#Plexus%20Finland"),
        )
        val endpoint = success.endpoints.single()
        assertEquals(187, endpoint.laneLatencyMs)
        assertEquals(61, endpoint.laneConnectMs)
        assertEquals(true, endpoint.laneDown)
    }

    @Test
    fun absentLaneMarkersDefaultToNoData() {
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(realityLink),
        )
        val endpoint = success.endpoints.single()
        assertEquals(null, endpoint.laneLatencyMs)
        assertEquals(null, endpoint.laneConnectMs)
        assertEquals(false, endpoint.laneDown)
    }

    @Test
    fun entryCountryMarkerIsPreservedNormalizedLowercase() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints(base + "&plexus-geo=RU#Plexus%20Finland"),
        )
        assertEquals("ru", success.endpoints.single().entryCountry)
    }

    @Test
    fun malformedEntryCountryMarkersAreIgnored() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        for (raw in listOf("russia", "r1", "rus", "", "12")) {
            val success = assertIs<SubscriptionParseResult.Success>(
                LegacySubscriptionParser.parseEndpoints(base + "&plexus-geo=$raw#Plexus%20Finland"),
            )
            assertNull(success.endpoints.single().entryCountry, "entry country must be absent for '$raw'")
        }
    }

    @Test
    fun malformedServerPriorityHintsAreIgnored() {
        val base = realityLink.substringBefore('?') + "?" + realityLink.substringAfter('?').substringBefore('#')
        for (raw in listOf("garbage", "1.5", "99999999999999999999", "")) {
            val success = assertIs<SubscriptionParseResult.Success>(
                LegacySubscriptionParser.parseEndpoints(base + "&plexus-prio=$raw#Plexus%20Finland"),
            )
            assertNull(success.endpoints.single().routePriority, "priority must be absent for '$raw'")
        }
    }

    @Test
    fun rejectsNonsenseAsNoEndpoints() {
        val result = LegacySubscriptionParser.parseEndpoints("not a subscription")
        assertEquals(
            SubscriptionParseError.NoEndpoints,
            assertIs<SubscriptionParseResult.Failure>(result).error,
        )
    }

    @Test
    fun rejectsMalformedVlessEndpoint() {
        val result = LegacySubscriptionParser.parseEndpoints("vless://$uuid@vpn.example:notaport?security=reality#x")
        assertEquals(
            SubscriptionParseError.InvalidEndpoint,
            assertIs<SubscriptionParseResult.Failure>(result).error,
        )
    }

    @Test
    fun detectsJsonArrayBody() {
        assertEquals(true, LegacySubscriptionParser.isJsonProfileBody("  []"))
    }

    @Test
    fun parsesSubscriptionMetadataHeaders() {
        val title = Base64.encode("Plexus · Pixel".encodeToByteArray())
        val headers = mapOf(
            "profile-title" to "base64:$title",
            "profile-update-interval" to "12",
            "subscription-userinfo" to "upload=10; download=90; total=1000; expire=123456",
            "subscription-userinfo-daily" to "upload=0; download=250; total=500; reset=123999",
        )
        val quota = SubscriptionMetadataParser.quota(headers)
        assertEquals("Plexus · Pixel", SubscriptionMetadataParser.profileTitle(headers))
        assertEquals(12, SubscriptionMetadataParser.updateIntervalHours(headers))
        assertEquals(100L, quota.usedBytes)
        assertEquals(1000L, quota.totalBytes)
        assertEquals(123456L, quota.expiresAtEpochSeconds)
        assertEquals(250L, quota.dailyUsedBytes)
        assertEquals(500L, quota.dailyTotalBytes)
        assertEquals(123999L, quota.dailyResetAtEpochSeconds)
    }
    @Test
    fun parsesBypassMetadataAndDropsMalformedAtoms() {
        val raw = "#plexus-bypass: ru,xn--p1ai,userapi.com,regexp:bad\n$realityLink\n"
        val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(raw))
        assertEquals(listOf("ru", "xn--p1ai", "userapi.com"), success.bypassDomains)
    }
    @Test
    fun parsesTheV2CatalogLineAndItsCustomStates() {
        val v2 = "#plexus-bypass-v2: ru=ru,vk.com|de=de,n26.com"
        val defaultPeer = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints("$v2\n$realityLink\n"))
        assertEquals(listOf("ru", "vk.com"), defaultPeer.bypassV2?.countryAtoms?.get("ru"))
        assertEquals(listOf("de", "n26.com"), defaultPeer.bypassV2?.countryAtoms?.get("de"))
        assertNull(defaultPeer.bypassV2?.customAtoms, "a default peer carries no custom key")

        val edited = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "$v2|custom=example.com,geoip:private\n$realityLink\n"))
        assertEquals(listOf("example.com", "geoip:private"), edited.bypassV2?.customAtoms)

        val cleared = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "$v2|custom=none\n$realityLink\n"))
        assertEquals(emptyList(), cleared.bypassV2?.customAtoms)

        val legacy = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-bypass: ru\n$realityLink\n"))
        assertNull(legacy.bypassV2, "a pre-v2 subscription carries no v2 state")
    }

    @Test
    fun parsesTheV3SplitTunnelLine() {
        val line = "#plexus-split-v3: v=1|mode=include|updated=1730000000000" +
            "|excl=ru,vk.com|incl=example.com,geoip:private" +
            "|exclapps=com.example.app|inclapps=org.foo,de.bar"
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints("$line\n$realityLink\n"),
        )
        val split = success.splitTunnel!!
        assertEquals(1, split.version)
        assertEquals(SplitTunnelMode.Include, split.mode)
        assertEquals(1730000000000L, split.updatedAtEpochMs)
        assertEquals(listOf("ru", "vk.com"), split.excludeDomains)
        assertEquals(listOf("example.com", "geoip:private"), split.includeDomains)
        assertEquals(listOf("com.example.app"), split.excludeApps)
        assertEquals(listOf("org.foo", "de.bar"), split.includeApps)
    }

    @Test
    fun v3SplitTunnelPreservesAbsentAndClearedDomainStates() {
        val absent = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000\n$realityLink\n"))
        val absentSplit = absent.splitTunnel!!
        assertNull(absentSplit.excludeDomains, "absent excl keeps catalog semantics")
        assertNull(absentSplit.includeDomains, "absent incl is unset")
        assertEquals(emptyList(), absentSplit.excludeApps)
        assertEquals(emptyList(), absentSplit.includeApps)

        val cleared = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000|excl=none|incl=none\n$realityLink\n"))
        val clearedSplit = cleared.splitTunnel!!
        assertEquals(emptyList(), clearedSplit.excludeDomains)
        assertEquals(emptyList(), clearedSplit.includeDomains)
    }

    @Test
    fun v3SplitTunnelParsesPerEntityModePair() {
        val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000|appmode=include|domainmode=exclude\n$realityLink\n"))
        val split = success.splitTunnel!!
        assertEquals(SplitTunnelMode.Include, split.appMode)
        assertEquals(SplitTunnelMode.Exclude, split.domainMode)
        assertEquals(SplitTunnelMode.Include, split.effectiveAppMode)
        assertEquals(SplitTunnelMode.Exclude, split.effectiveDomainMode)
    }

    @Test
    fun v3SplitTunnelWithoutEntityModesFallsBackToAccountWideMode() {
        val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000\n$realityLink\n"))
        val split = success.splitTunnel!!
        assertNull(split.appMode)
        assertNull(split.domainMode)
        assertEquals(SplitTunnelMode.Exclude, split.effectiveAppMode)
        assertEquals(SplitTunnelMode.Exclude, split.effectiveDomainMode)
    }

    @Test
    fun malformedEntityModePairDropsOnlyThePairNeverTheLine() {
        val cases = listOf(
            "appmode=include",
            "domainmode=exclude",
            "appmode=sideways|domainmode=exclude",
            "appmode=include|domainmode=",
        )
        for (pair in cases) {
            val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
                "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000|$pair\n$realityLink\n"))
            val split = success.splitTunnel
            assertNotNull(split, "malformed entity modes must not discard the line: $pair")
            assertNull(split!!.appMode)
            assertNull(split.domainMode)
            assertEquals(SplitTunnelMode.Exclude, split.effectiveAppMode)
        }
    }

    @Test
    fun malformedV3SplitTunnelLinesAreDiscardedWholesale() {
        val cases = listOf(
            "v=2|mode=exclude|updated=1730000000000",
            "v=1|updated=1730000000000",
            "v=1|mode= sideways |updated=1730000000000",
            "v=1|mode=exclude",
            "v=1|mode=exclude|updated=0",
            "v=1|mode=exclude|updated=1730000000000|excl=regexp:bad",
            "v=1|mode=exclude|updated=1730000000000|inclapps=com.example-app",
            "v=1|mode=include|updated=1730000000000",
            "v=1|mode=include|updated=1730000000000|incl=none|inclapps=",
        )
        for (line in cases) {
            val success = assertIs<SubscriptionParseResult.Success>(
                LegacySubscriptionParser.parseEndpoints("#plexus-split-v3: $line\n$realityLink\n"),
            )
            assertNull(success.splitTunnel, "malformed v3 line must be discarded: $line")
        }
    }

    @Test
    fun v3SplitTunnelIgnoresUnknownKeysForForwardCompatibility() {
        val success = assertIs<SubscriptionParseResult.Success>(LegacySubscriptionParser.parseEndpoints(
            "#plexus-split-v3: v=1|mode=exclude|updated=1730000000000|future=yes\n$realityLink\n"))
        assertEquals(SplitTunnelMode.Exclude, success.splitTunnel!!.mode)
    }

    @Test
    fun parsesTheVkturnMetadataLine() {
        val usec = Base64.encode(ByteArray(24) { it.toByte() })
        val fp1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val fp2 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val line = "#plexus-vkturn: v=2|term=msk1:192.0.2.10:46001@$fp1," +
            "fi1:turn.example.com:443@$fp2|kid=0123456789abcdef|usec=$usec|streams=2"
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints("$line\n$realityLink\n"),
        )
        val metadata = success.vkturn!!
        assertEquals(2, metadata.version)
        assertEquals(2, metadata.terminators.size)
        assertEquals("msk1", metadata.terminators[0].id)
        assertEquals("192.0.2.10", metadata.terminators[0].host)
        assertEquals(46001, metadata.terminators[0].port)
        assertEquals(fp1, metadata.terminators[0].certFingerprint)
        assertEquals("fi1", metadata.terminators[1].id)
        assertEquals("turn.example.com", metadata.terminators[1].host)
        assertEquals(443, metadata.terminators[1].port)
        assertEquals(fp2, metadata.terminators[1].certFingerprint)
        assertEquals("0123456789abcdef", metadata.kid)
        assertEquals(usec, metadata.userSecret)
        assertEquals(2, metadata.streams)
    }

    @Test
    fun vkturnMetadataIsAbsentWithoutTheLine() {
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints("$realityLink\n"),
        )
        assertNull(success.vkturn, "a terminator-less fleet carries no vkturn metadata")
    }

    @Test
    fun malformedVkturnLinesAreDiscardedWholesale() {
        val usec = Base64.encode(ByteArray(24) { it.toByte() })
        val fp = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val valid = "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2"
        val cases = listOf(
            // legacy v1 fleet-secret shape: hard-rejected by design
            "v=1|term=msk1:192.0.2.10:46001|secret=$usec|streams=2",
            // broken version/missing keys
            "v=3|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            valid.replace("kid=0123456789abcdef|", ""),
            valid.replace("usec=$usec|", ""),
            valid.replace("streams=2", ""),
            // terminator entry shape
            "v=2|term=|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=Msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:not_a_host:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:999.999.999.999:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:0@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:70000@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10@$fp|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:46001|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:46001@zzzz|kid=0123456789abcdef|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:46001@${'$'}fp@extra|kid=0123456789abcdef|usec=$usec|streams=2",
            // kid shape
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcde|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef00|usec=$usec|streams=2",
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789ABCDEF|usec=$usec|streams=2",
            // usec shape
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=!!!|streams=2",
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=${Base64.encode(ByteArray(8) { it.toByte() })}|streams=2",
            // streams bounds
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=0",
            "v=2|term=msk1:192.0.2.10:46001@$fp|kid=0123456789abcdef|usec=$usec|streams=9",
        )
        for (line in cases) {
            val success = assertIs<SubscriptionParseResult.Success>(
                LegacySubscriptionParser.parseEndpoints("#plexus-vkturn: $line\n$realityLink\n"),
            )
            assertNull(success.vkturn, "malformed vkturn line must be discarded: $line")
        }
    }

    @Test
    fun firstVkturnLineWinsWhenDuplicated() {
        val fp = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val first = "#plexus-vkturn: v=2|term=msk1:192.0.2.10:46001@$fp" +
            "|kid=0123456789abcdef|usec=${Base64.encode(ByteArray(24) { it.toByte() })}|streams=2"
        val second = "#plexus-vkturn: v=2|term=fi1:turn.example.com:443@$fp" +
            "|kid=fedcba9876543210|usec=${Base64.encode(ByteArray(24) { (it + 1).toByte() })}|streams=4"
        val success = assertIs<SubscriptionParseResult.Success>(
            LegacySubscriptionParser.parseEndpoints("$first\n$second\n$realityLink\n"),
        )
        val metadata = success.vkturn!!
        assertEquals("msk1", metadata.terminators.single().id)
        assertEquals(2, metadata.streams)
    }
}
