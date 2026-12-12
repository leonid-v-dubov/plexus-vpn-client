package ing.plexus.vpn.settings

import ing.plexus.vpn.FakeAndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VpnSettingsStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var store: VpnSettingsStore

    @Before
    fun setUp() {
        store = VpnSettingsStore(FakeAndroidContext(temporaryFolder.newFolder()))
    }

    @Test
    fun `desired connected defaults to explicit off`() {
        assertFalse(store.vpnDesiredConnected())
        assertEquals(0L, store.vpnDesiredConnectedAt())
    }

    @Test
    fun `desired connected persists synchronously`() {
        store.setVpnDesiredConnected(true)

        assertTrue(store.vpnDesiredConnected())
        assertTrue(store.vpnDesiredConnectedAt() > 0L)
    }

    @Test
    fun `completed-session restore eligibility persists independently`() {
        assertFalse(store.vpnSessionWasConnected())

        store.setVpnSessionWasConnected(true)
        assertTrue(store.vpnSessionWasConnected())

        store.setVpnSessionWasConnected(false)
        assertFalse(store.vpnSessionWasConnected())
    }

    @Test
    fun `pause deadline can be set and cleared`() {
        store.setVpnPauseUntil(123_456L)
        assertEquals(123_456L, store.vpnPauseUntil())

        store.setVpnPauseUntil(null)
        assertEquals(0L, store.vpnPauseUntil())
    }
    @Test
    fun `dns filtering defaults on with both categories enabled`() {
        val config = store.dnsFilterConfig()

        assertTrue(config.enabled)
        assertTrue(store.load().dnsFilterEnabled)
        assertTrue(config.blockAdsTrackers)
        assertTrue(config.blockThreats)
        assertTrue(config.allowlist.isEmpty())
    }

    @Test
    fun `dns filtering opt out and settings persist`() {
        store.setDnsFilterEnabled(false)
        store.setDnsFilterAdsTrackersEnabled(false)
        store.setDnsFilterThreatsEnabled(true)
        store.setDnsFilterAllowlist(listOf("example.com", "api.example.org"))

        val loaded = store.load()
        val config = store.dnsFilterConfig()
        assertFalse(loaded.dnsFilterEnabled)
        assertFalse(config.enabled)
        assertFalse(loaded.dnsFilterAdsTrackersEnabled)
        assertTrue(loaded.dnsFilterThreatsEnabled)
        assertEquals(listOf("example.com", "api.example.org"), loaded.dnsFilterAllowlist)
        assertEquals(loaded.dnsFilterAllowlist, config.allowlist)
    }

}
