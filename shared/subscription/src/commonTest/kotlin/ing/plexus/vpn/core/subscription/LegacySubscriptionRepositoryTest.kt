package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.api.SubscriptionApi
import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.domain.EndpointSelectionIds
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class LegacySubscriptionRepositoryTest {
    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val first = "vless://$uuid@vpn.example:8443" +
        "?security=reality&encryption=none&pbk=pubKey&fp=chrome&sni=edge.example" +
        "&sid=ab12&flow=xtls-rprx-vision&type=tcp#Plexus%20Finland%20%C2%B7%20Pixel"
    private val second = "vless://$uuid@cdn.example:443" +
        "?security=tls&encryption=none&type=xhttp&path=%2Fsecret%2F&host=cdn.example" +
        "&sni=cdn.example&fp=chrome#Plexus%20Finland%20%C2%B7%20Pixel"
    private val url = "https://vpn.plexus.ing/sub/abcdefgh"

    @Test
    fun importFetchesParsesSelectsAndStoresSnapshot() {
        val transport = FakeTransport(successBody("#plexus-bypass: ru,userapi.com\n$first\n$second"))
        val store = FakeStore()
        val repository = repository(transport, store)

        val result = repository.importSubscription(url)

        assertTrue(result.success)
        val snapshot = result.snapshot!!
        assertEquals(2, snapshot.endpoints.size)
        assertEquals(snapshot.endpoints.first().id, snapshot.selectedEndpointId)
        assertEquals(100L, snapshot.quota.usedBytes)
        assertEquals(1000L, snapshot.quota.totalBytes)
        assertEquals("Plexus · Pixel", snapshot.profileTitle)
        assertEquals(12, snapshot.updateIntervalHours)
        assertEquals(listOf("ru", "userapi.com"), snapshot.bypassDomains)
        assertEquals(snapshot, store.saved)
    }

    @Test
    fun refreshCarriesVkturnMetadataIntoTheSnapshot() {
        val secret = Base64.encode(ByteArray(24) { it.toByte() })
        val fp = "abcdef0123456789".repeat(4)
        val vkturnLine = "#plexus-vkturn: v=2|term=msk1:192.0.2.10:46001@$fp" +
            "|kid=0123456789abcdef|usec=$secret|streams=2"
        val transport = FakeTransport(successBody("$vkturnLine\n$first"))
        val repository = repository(transport, FakeStore())

        val result = repository.importSubscription(url)

        assertTrue(result.success)
        val metadata = result.snapshot!!.vkturn!!
        assertEquals("msk1", metadata.terminators.single().id)
        assertEquals(46001, metadata.terminators.single().port)
        assertEquals(secret, metadata.userSecret)
        assertEquals("0123456789abcdef", metadata.kid)
        assertEquals(2, metadata.streams)
    }

    @Test
    fun refreshCarriesSplitTunnelV3MetadataIntoTheSnapshot() {
        val splitLine = "#plexus-split-v3: v=1|mode=include|updated=1730000000000" +
            "|incl=example.com|inclapps=org.foo"
        val transport = FakeTransport(successBody("$splitLine\n$first"))
        val repository = repository(transport, FakeStore())

        val result = repository.importSubscription(url)

        assertTrue(result.success)
        val split = result.snapshot!!.splitTunnel!!
        assertEquals(SplitTunnelMode.Include, split.mode)
        assertEquals(1730000000000L, split.updatedAtEpochMs)
        assertEquals(listOf("example.com"), split.includeDomains)
        assertEquals(listOf("org.foo"), split.includeApps)
    }

    @Test
    fun refreshPreservesSelectionWhenEndpointStillExists() {
        val transport = FakeTransport(successBody("$first\n$second"))
        val store = FakeStore()
        val repository = repository(transport, store)
        val imported = repository.importSubscription(url).snapshot!!
        val secondId = imported.endpoints[1].id
        repository.selectEndpoint(secondId)

        val refreshed = repository.refresh()

        assertTrue(refreshed.success)
        assertEquals(secondId, refreshed.snapshot!!.selectedEndpointId)
    }

    @Test
    fun automaticFastestEuSelectionPersistsAcrossRefresh() {
        val transport = FakeTransport(successBody("$first\n$second"))
        val repository = repository(transport, FakeStore())
        repository.importSubscription(url)

        val selected = repository.selectEndpoint(EndpointSelectionIds.AutomaticFastestEu)
        val refreshed = repository.refresh()

        assertEquals(EndpointSelectionIds.AutomaticFastestEu, selected!!.selectedEndpointId)
        assertTrue(refreshed.success)
        assertEquals(EndpointSelectionIds.AutomaticFastestEu, refreshed.snapshot!!.selectedEndpointId)
    }

    @Test
    fun refreshFailureKeepsCachedSnapshotNonBlocking() {
        val transport = FakeTransport(successBody("$first\n$second"))
        val store = FakeStore()
        val repository = repository(transport, store)
        val imported = repository.importSubscription(url).snapshot!!
        transport.result = SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, 404)

        val refreshed = repository.refresh()

        assertEquals(SubscriptionError.SubscriptionNotFound, refreshed.error)
        assertEquals(imported.endpoints.map { it.id }, refreshed.snapshot!!.endpoints.map { it.id })
    }

    @Test
    fun removeSubscriptionClearsStoredSnapshot() {
        val transport = FakeTransport(successBody(first))
        val store = FakeStore()
        val repository = repository(transport, store)
        repository.importSubscription(url)

        val removed = repository.removeSubscription()

        assertTrue(removed)
        assertNull(store.saved)
        assertNull(repository.current())
    }

    @Test
    fun automaticRefreshWaitsAtLeastTwentyFourHours() {
        val transport = FakeTransport(successBody(first))
        var now = 100_000L
        val repository = LegacySubscriptionRepository(SubscriptionApi(transport), FakeStore()) { now }
        val snapshot = SubscriptionSnapshot(
            subscriptionUrl = url,
            fetchedAtEpochSeconds = 100_000L - 23L * 3600L,
            updateIntervalHours = 12,
        )

        assertFalse(repository.refreshDue(snapshot))
        assertEquals(
            LegacySubscriptionRepository.MinimumAutomaticRefreshIntervalHours,
            LegacySubscriptionRepository.automaticRefreshIntervalHours(snapshot),
        )

        now += 3600L
        assertTrue(repository.refreshDue(snapshot))
    }

    @Test
    fun automaticRefreshHonorsLongerServerIntervals() {
        val transport = FakeTransport(successBody(first))
        var now = 100_000L
        val repository = LegacySubscriptionRepository(SubscriptionApi(transport), FakeStore()) { now }
        val snapshot = SubscriptionSnapshot(
            subscriptionUrl = url,
            fetchedAtEpochSeconds = 100_000L - 24L * 3600L,
            updateIntervalHours = 48,
        )

        assertFalse(repository.refreshDue(snapshot))
        now += 24L * 3600L
        assertTrue(repository.refreshDue(snapshot))
    }

    @Test
    fun acceptsTheMachineApiHostSubscriptionShape() {
        val transport = FakeTransport(successBody(first))
        val repository = repository(transport, FakeStore())

        val result = repository.importSubscription("https://api.plexus.ing/vpn/sub/abcdefgh")

        assertNull(result.error)
        assertEquals(1, transport.calls)
    }

    @Test
    fun rejectsInvalidSubscriptionUrlShapeBeforeFetching() {
        val transport = FakeTransport(successBody(first))
        val repository = repository(transport, FakeStore())

        val result = repository.importSubscription("http://vpn.plexus.ing/sub/abcdefgh")

        assertEquals(SubscriptionError.InvalidUrl, result.error)
        assertNull(result.snapshot)
        assertEquals(0, transport.calls)
    }

    private fun repository(transport: FakeTransport, store: FakeStore): LegacySubscriptionRepository =
        LegacySubscriptionRepository(SubscriptionApi(transport), store) { 1_000L }

    private fun successBody(rawLinks: String): SubscriptionTransportResult.Success {
        val encoded = Base64.encode(rawLinks.encodeToByteArray())
        val title = Base64.encode("Plexus · Pixel".encodeToByteArray())
        return SubscriptionTransportResult.Success(
            SubscriptionHttpResponse(
                200,
                encoded,
                mapOf(
                    "profile-title" to "base64:$title",
                    "profile-update-interval" to "12",
                    "subscription-userinfo" to "upload=10; download=90; total=1000",
                ),
            ),
        )
    }

    private class FakeTransport(
        var result: SubscriptionTransportResult,
    ) : SubscriptionTransport {
        var calls = 0
        override fun GET(url: String, accept: String): SubscriptionTransportResult {
            calls++
            return result
        }
    }

    private class FakeStore : SubscriptionStore {
        var saved: SubscriptionSnapshot? = null
        override fun load(): SubscriptionSnapshot? = saved
        override fun save(snapshot: SubscriptionSnapshot) {
            saved = snapshot
        }
        override fun clear() {
            saved = null
        }
    }
}
