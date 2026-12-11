package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.api.VkturnMintTransport
import ing.plexus.vpn.core.api.VkturnPeerApi
import ing.plexus.vpn.core.domain.VkturnDeviceState
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class VkturnDevicePeerManagerTest {
    private val url = "https://vpn.plexus.ing/sub/abcdefgh"
    private val otherUrl = "https://vpn.plexus.ing/sub/zxywvuts"
    private val deviceId = "11111111-2222-3333-4444-555555555555"
    private val privateKey = Base64.encode(ByteArray(32) { it.toByte() })
    private val publicKey = Base64.encode(ByteArray(32) { (it + 3).toByte() })
    private val serverKey = Base64.encode(ByteArray(32) { (it + 7).toByte() })
    private val mintBody = """{"version":1,"address":"10.9.9.17/32","serverPublicKey":"$serverKey",""" +
        """"jc":8,"jmin":47,"jmax":295,"s1":96,"s2":17,"h1":406609121,"h2":1052012325,""" +
        """"h3":1026978903,"h4":3300000000,"mtu":880,"persistentKeepalive":25}"""

    private fun storedState(subscriptionUrl: String = url) = VkturnDeviceState(
        deviceId = deviceId,
        privateKey = privateKey,
        publicKey = publicKey,
        address = "10.9.9.17/32",
        serverPublicKey = serverKey,
        jc = 8,
        mtu = 880,
        persistentKeepalive = 25,
        subscriptionUrl = subscriptionUrl,
        mintedAtEpochSeconds = 500L,
    )

    private fun manager(
        store: FakeDeviceStore,
        mint: SubscriptionTransportResult = successMint(),
        keypair: Pair<String, String>? = privateKey to publicKey,
    ): VkturnDevicePeerManager = VkturnDevicePeerManager(
        store = store,
        keygen = VkturnKeygen {
            keypair ?: throw IllegalStateException("keygen broken")
        },
        api = VkturnPeerApi(VkturnMintTransport { _, _ -> mint }),
        nowEpochSeconds = { 1000L },
        newDeviceId = { deviceId },
    )

    private fun successMint(body: String = mintBody): SubscriptionTransportResult.Success =
        SubscriptionTransportResult.Success(SubscriptionHttpResponse(200, body))

    @Test
    fun reusesAHealthyStoredPeerForTheSameSubscription() {
        val store = FakeDeviceStore(storedState())
        val manager = manager(store)

        val result = manager.ensureDevicePeer(url)

        assertTrue(result.success)
        assertEquals(storedState(), result.state)
        assertEquals(0, store.saveCalls, "a matching stored peer must not re-mint")
    }

    @Test
    fun remintsForAnotherSubscriptionKeepingTheInstallDeviceId() {
        val store = FakeDeviceStore(storedState(subscriptionUrl = otherUrl))
        var mintedDeviceId: String? = null
        var mintedPublicKey: String? = null
        val api = VkturnPeerApi(VkturnMintTransport { _, body ->
            mintedDeviceId = body.substringAfter("\"deviceId\":\"").substringBefore('"')
            mintedPublicKey = body.substringAfter("\"publicKey\":\"").substringBefore('"')
            successMint()
        })
        val manager = VkturnDevicePeerManager(
            store = store,
            keygen = VkturnKeygen { privateKey to publicKey },
            api = api,
            nowEpochSeconds = { 1000L },
            newDeviceId = { "unused-id" },
        )

        val result = manager.ensureDevicePeer(url)

        assertTrue(result.success)
        assertEquals(deviceId, mintedDeviceId, "the per-install deviceId survives subscription changes")
        assertEquals(publicKey, mintedPublicKey)
        assertEquals(url, result.state!!.subscriptionUrl)
        assertEquals(url, store.saved!!.subscriptionUrl)
    }

    @Test
    fun dropsAStoredPeerWhoseKeyMaterialNoLongerValidates() {
        val corrupt = storedState().copy(publicKey = "not-a-key")
        val store = FakeDeviceStore(corrupt)
        val manager = manager(store)

        val result = manager.ensureDevicePeer(url)

        assertTrue(result.success)
        assertTrue(store.cleared, "an inconsistent stored keypair must be dropped")
        assertEquals(url, result.state!!.subscriptionUrl)
    }

    @Test
    fun mintFailureKeepsThePreviouslyStoredPeer() {
        val stale = storedState(subscriptionUrl = otherUrl)
        val store = FakeDeviceStore(stale)
        val manager = manager(
            store,
            mint = SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, 502),
        )

        val result = manager.ensureDevicePeer(url)

        assertEquals(VkturnDevicePeerError.GatewayUnavailable, result.error)
        assertEquals(stale, result.state, "the previous device peer survives a failed mint")
        assertEquals(stale, store.saved, "a failed mint must not wipe stored material")
    }

    @Test
    fun mintFailureKindsPropagate() {
        val store = FakeDeviceStore(null)
        val manager = manager(
            store,
            mint = SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, 404),
        )

        val result = manager.ensureDevicePeer(url)

        assertFalse(result.success)
        assertEquals(VkturnDevicePeerError.TokenUnknown, result.error)
        assertNull(store.saved)
    }

    @Test
    fun malformedMintResponsesReject() {
        val store = FakeDeviceStore(null)
        val manager = manager(store, mint = successMint("""{"version":9}"""))

        val result = manager.ensureDevicePeer(url)

        assertFalse(result.success)
        assertEquals(VkturnDevicePeerError.MalformedResponse, result.error)
        assertNull(store.saved)
    }

    @Test
    fun keygenFailureReportsAndDoesNotMint() {
        val store = FakeDeviceStore(null)
        val manager = manager(store, keypair = null)

        val result = manager.ensureDevicePeer(url)

        assertFalse(result.success)
        assertEquals(VkturnDevicePeerError.KeygenUnavailable, result.error)
    }

    @Test
    fun malformedKeypairsReportKeygenFailure() {
        val store = FakeDeviceStore(null)
        val manager = manager(store, keypair = "too-short" to publicKey)

        val result = manager.ensureDevicePeer(url)

        assertFalse(result.success)
        assertEquals(VkturnDevicePeerError.KeygenUnavailable, result.error)
    }

    @Test
    fun rotateMintsAFreshKeypairForTheSameDeviceId() {
        val rotatedPrivate = Base64.encode(ByteArray(32) { (it + 11).toByte() })
        val rotatedPublic = Base64.encode(ByteArray(32) { (it + 13).toByte() })
        val store = FakeDeviceStore(storedState())
        var mintedDeviceId: String? = null
        var mintedPublicKey: String? = null
        val api = VkturnPeerApi(VkturnMintTransport { _, body ->
            mintedDeviceId = body.substringAfter("\"deviceId\":\"").substringBefore('"')
            mintedPublicKey = body.substringAfter("\"publicKey\":\"").substringBefore('"')
            successMint()
        })
        val manager = VkturnDevicePeerManager(
            store = store,
            keygen = VkturnKeygen { rotatedPrivate to rotatedPublic },
            api = api,
            nowEpochSeconds = { 1000L },
            newDeviceId = { "unused-id" },
        )

        val result = manager.rotate(url)

        assertTrue(result.success)
        assertEquals(deviceId, mintedDeviceId)
        assertEquals(rotatedPublic, mintedPublicKey)
        assertEquals(rotatedPrivate, result.state!!.privateKey)
        assertEquals(rotatedPublic, store.saved!!.publicKey)
    }

    @Test
    fun storageFailureReportsWithoutPersisting() {
        val store = FakeDeviceStore(null).apply { failOnSave = true }
        val manager = manager(store)

        val result = manager.ensureDevicePeer(url)

        assertEquals(VkturnDevicePeerError.StorageUnavailable, result.error)
        assertNull(result.state)
        assertNull(store.saved)
    }

    @Test
    fun clearPassesThroughToTheStore() {
        val store = FakeDeviceStore(storedState())
        val manager = manager(store)

        assertTrue(manager.clear())
        assertTrue(store.cleared)
        assertNull(store.saved)
    }

    @Test
    fun emittedTunnelConfigMatchesTheAwgmobileShape() {
        val manager = manager(FakeDeviceStore(null))
        val state = VkturnDeviceState(
            deviceId = deviceId,
            privateKey = privateKey,
            publicKey = publicKey,
            address = "10.9.9.17/32",
            serverPublicKey = serverKey,
            jc = 8,
            jmin = 47,
            jmax = 295,
            s1 = 96,
            s2 = 17,
            h1 = 406609121L,
            h2 = 1052012325L,
            h3 = 1026978903L,
            h4 = 3300000000L,
            mtu = 880,
            persistentKeepalive = 25,
            subscriptionUrl = url,
            mintedAtEpochSeconds = 1000L,
        )

        val config = manager.buildTunnelConfigJson(state, shimPort = 47818)

        assertEquals(
            """{"private_key":"$privateKey","address":"10.9.9.17/32",""" +
                """"server_pub":"$serverKey","endpoint":"127.0.0.1:47818",""" +
                """"jc":8,"jmin":47,"jmax":295,"s1":96,"s2":17,""" +
                """"h1":406609121,"h2":1052012325,"h3":1026978903,"h4":3300000000,""" +
                """"persistent_keepalive":25,"mtu":880}""",
            config,
        )
    }

    @Test
    fun absentObfuscationIntsEmitAsZero() {
        val manager = manager(FakeDeviceStore(null))
        val state = storedState().copy(
            jc = null, jmin = null, jmax = null, s1 = null, s2 = null,
            h1 = null, h2 = null, h3 = null, h4 = null,
        )

        val config = manager.buildTunnelConfigJson(state, shimPort = 1)

        assertTrue(config.contains("\"jc\":0"))
        assertTrue(config.contains("\"h4\":0"))
        assertTrue(config.contains("\"endpoint\":\"127.0.0.1:1\""))
    }

    @Test
    fun errorResultsContainNoKeyMaterial() {
        val store = FakeDeviceStore(null)
        val manager = manager(store, mint = successMint("""{"version":9}"""))

        val result = manager.ensureDevicePeer(url)

        assertFalse(result.toString().contains(privateKey))
        assertFalse(result.toString().contains(publicKey))
        assertFalse(result.toString().contains(deviceId))
    }

    private class FakeDeviceStore(
        var saved: VkturnDeviceState?,
    ) : VkturnDeviceStore {
        var cleared = false
        var saveCalls = 0
        var failOnSave = false

        override fun loadVkturnDevice(): VkturnDeviceState? = saved
        override fun saveVkturnDevice(state: VkturnDeviceState) {
            saveCalls++
            if (failOnSave) throw IllegalStateException("store broken")
            saved = state
        }
        override fun clearVkturnDevice() {
            cleared = true
            saved = null
        }
    }
}
