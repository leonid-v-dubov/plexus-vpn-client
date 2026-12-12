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
}
