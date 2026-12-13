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
    fun `kill switch defaults on for never-toggled installs`() {
        assertTrue(store.killSwitchEnabled())
    }

    @Test
    fun `kill switch explicit choice survives the default flip`() {
        store.setKillSwitchEnabled(false)
        assertFalse(store.killSwitchEnabled())

        store.setKillSwitchEnabled(true)
        assertTrue(store.killSwitchEnabled())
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

    @Test
    fun `vkturn consent is absent by default`() {
        val now = 1_000_000L
        assertFalse(store.vkturnConsentValid(now))
        assertEquals(0L, store.vkturnConsentExpiresAtMs(now))
        assertEquals(0L, store.vkturnConsentDeclinedAtMs())
        assertEquals(0L, store.vkturnConsentPendingSinceMs())
    }

    @Test
    fun `granted vkturn consent is valid inside the window and expires`() {
        val now = 1_000_000L
        store.grantVkturnConsent(now)

        assertTrue(store.vkturnConsentValid(now))
        assertTrue(store.vkturnConsentValid(now + 6L * 24 * 60 * 60 * 1000))
        assertFalse(
            "the consent must lapse after the 7-day validity window",
            store.vkturnConsentValid(now + 8L * 24 * 60 * 60 * 1000),
        )
    }

    @Test
    fun `granting vkturn consent clears decline and pending markers`() {
        val now = 1_000_000L
        store.markVkturnConsentPending(now)
        store.markVkturnConsentDeclined(now)
        store.grantVkturnConsent(now)

        assertEquals(0L, store.vkturnConsentDeclinedAtMs())
        assertEquals(0L, store.vkturnConsentPendingSinceMs())
    }

    @Test
    fun `revoking vkturn consent invalidates immediately`() {
        val now = 1_000_000L
        store.grantVkturnConsent(now)
        store.revokeVkturnConsent()

        assertFalse(store.vkturnConsentValid(now))
        assertEquals(0L, store.vkturnConsentPendingSinceMs())
    }

    @Test
    fun `decline cooldown follows the policy window`() {
        val now = 1_000_000L
        assertFalse(store.vkturnConsentDeclineCooldownActive(now))

        store.markVkturnConsentDeclined(now)
        assertTrue(store.vkturnConsentDeclineCooldownActive(now + 60_000L))
        assertFalse(
            "the cooldown lapses after 24 hours",
            store.vkturnConsentDeclineCooldownActive(now + 25L * 60 * 60 * 1000),
        )
    }

    @Test
    fun `pending marker is first-write-wins until cleared`() {
        val now = 1_000_000L
        store.markVkturnConsentPending(now)
        store.markVkturnConsentPending(now + 500_000L)

        assertEquals(now, store.vkturnConsentPendingSinceMs())

        store.clearVkturnConsentPending()
        assertEquals(0L, store.vkturnConsentPendingSinceMs())

        store.markVkturnConsentPending(now + 900_000L)
        assertEquals(now + 900_000L, store.vkturnConsentPendingSinceMs())
    }
}
