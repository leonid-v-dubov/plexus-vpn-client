package ing.plexus.vpn.core.api

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class VkturnPeerApiTest {
    private val subscriptionUrl = "https://vpn.plexus.ing/sub/abcdefgh"
    private val deviceId = "11111111-2222-3333-4444-555555555555"
    private val publicKey = Base64.encode(ByteArray(32) { it.toByte() })
    private val serverKey = Base64.encode(ByteArray(32) { (it + 7).toByte() })
    private val validBody = """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey",""" +
        """"jc":8,"jmin":47,"jmax":295,"s1":96,"s2":17,"h1":406609121,"h2":1052012325,""" +
        """"h3":1026978903,"h4":3300000000,"mtu":880,"persistentKeepalive":25}"""

    @Test
    fun mintPostsDeviceIdAndPublicKeyToThePeerSuffix() {
        val transport = FakeMintTransport(SubscriptionTransportResult.Success(response(validBody)))
        val api = VkturnPeerApi(transport)

        val result = api.mint(subscriptionUrl, deviceId, publicKey)

        assertIs<VkturnMintResult.Success>(result)
        assertEquals("$subscriptionUrl/vkturn-peer", transport.url)
        assertTrue(transport.body!!.contains("\"deviceId\":\"$deviceId\""))
        assertTrue(transport.body!!.contains("\"publicKey\":\"$publicKey\""))
    }

    @Test
    fun parsesTheFullPeerParameterShape() {
        val api = VkturnPeerApi(FakeMintTransport(SubscriptionTransportResult.Success(response(validBody))))

        val result = api.mint(subscriptionUrl, deviceId, publicKey)

        val params = assertIs<VkturnMintResult.Success>(result).params
        assertEquals("10.9.9.17/32", params.address)
        assertEquals(serverKey, params.serverPublicKey)
        assertEquals(8, params.jc)
        assertEquals(47, params.jmin)
        assertEquals(295, params.jmax)
        assertEquals(96, params.s1)
        assertEquals(17, params.s2)
        assertEquals(406609121L, params.h1)
        assertEquals(1052012325L, params.h2)
        assertEquals(1026978903L, params.h3)
        assertEquals(3300000000L, params.h4, "h values above Int.MAX_VALUE must survive")
        assertEquals(880, params.mtu)
        assertEquals(25, params.persistentKeepalive)
    }

    @Test
    fun absentObfuscationAndHintFieldsKeepDefaults() {
        val api = VkturnPeerApi(FakeMintTransport(
            SubscriptionTransportResult.Success(
                response("""{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey"}"""),
            ),
        ))

        val params = assertIs<VkturnMintResult.Success>(
            api.mint(subscriptionUrl, deviceId, publicKey),
        ).params

        assertNull(params.jc)
        assertNull(params.h1)
        assertEquals(880, params.mtu)
        assertEquals(25, params.persistentKeepalive)
    }

    @Test
    fun outOfRangeHintsClampToDefaults() {
        val api = VkturnPeerApi(FakeMintTransport(
            SubscriptionTransportResult.Success(
                response("""{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey",""" +
                    """"mtu":9000,"persistentKeepalive":999}"""),
            ),
        ))

        val params = assertIs<VkturnMintResult.Success>(
            api.mint(subscriptionUrl, deviceId, publicKey),
        ).params

        assertEquals(880, params.mtu)
        assertEquals(25, params.persistentKeepalive)
    }

    @Test
    fun rejectsMalformedResponseShapes() {
        val malformed = listOf(
            """{"version":2,"address":"10.9.9.17/32","serverPublicKey":"$serverKey"}""",
            """{"version":1,"serverPublicKey":"$serverKey"}""",
            """{"version":1,"address":"10.9.9.17","serverPublicKey":"$serverKey"}""",
            """{"version":1,"address":"not-an-ip/32","serverPublicKey":"$serverKey"}""",
            """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"dG9vLXNob3J0"}""",
            """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey","h1":5000000000}""",
            """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey","h1":-1}""",
            """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey","jc":"eight"}""",
            "not json at all",
            """["version",1]""",
        )
        for (body in malformed) {
            val api = VkturnPeerApi(FakeMintTransport(SubscriptionTransportResult.Success(response(body))))
            val result = api.mint(subscriptionUrl, deviceId, publicKey)
            assertEquals(
                VkturnMintError.MalformedResponse,
                assertIs<VkturnMintResult.Failure>(result).error,
                "body must be rejected: $body",
            )
        }
    }

    @Test
    fun mapsDistinctHttpStatuses() {
        for ((status, expected) in mapOf(
            400 to VkturnMintError.RequestMalformed,
            404 to VkturnMintError.TokenUnknown,
            502 to VkturnMintError.GatewayUnavailable,
            500 to VkturnMintError.HttpRejected,
            429 to VkturnMintError.HttpRejected,
        )) {
            val api = VkturnPeerApi(FakeMintTransport(
                SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, status),
            ))
            val result = api.mint(subscriptionUrl, deviceId, publicKey)
            assertEquals(expected, assertIs<VkturnMintResult.Failure>(result).error)
        }
    }

    @Test
    fun transportFailureKindsPassThrough() {
        for ((kind, expected) in mapOf(
            SubscriptionTransportFailureKind.InvalidUrl to VkturnMintError.InvalidUrl,
            SubscriptionTransportFailureKind.Tls to VkturnMintError.SecureConnectionFailed,
            SubscriptionTransportFailureKind.Network to VkturnMintError.NetworkUnavailable,
        )) {
            val api = VkturnPeerApi(FakeMintTransport(SubscriptionTransportResult.Failure(kind)))
            val result = api.mint(subscriptionUrl, deviceId, publicKey)
            assertEquals(expected, assertIs<VkturnMintResult.Failure>(result).error)
        }
    }

    @Test
    fun failureResultsNeverCarryResponseBodies() {
        val leaked = "server-private-payload-42"
        val api = VkturnPeerApi(FakeMintTransport(
            SubscriptionTransportResult.Success(response("""{"error":"$leaked"}""")),
        ))

        val failure = assertIs<VkturnMintResult.Failure>(api.mint(subscriptionUrl, deviceId, publicKey))

        assertEquals(VkturnMintError.MalformedResponse, failure.error)
        assertTrue(!failure.toString().contains(leaked))
    }

    private fun response(body: String) = SubscriptionHttpResponse(200, body)

    private class FakeMintTransport(
        var result: SubscriptionTransportResult,
    ) : VkturnMintTransport {
        var url: String? = null
        var body: String? = null
        override fun POST(url: String, jsonBody: String): SubscriptionTransportResult {
            this.url = url
            this.body = jsonBody
            return result
        }
    }
}
