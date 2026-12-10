package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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
}
