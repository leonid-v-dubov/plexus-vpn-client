package ing.plexus.vpn.reliability

import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.settings.VpnSettingsStore
import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestorationNotifyPolicyTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `long process death episodes are surfaced`() {
        assertTrue(
            RestorationNotifyPolicy.shouldNotify(
                durationMs = 43 * 60_000L,
                evidence = VpnRestorationTracker.EvidenceProcessDeath,
            ),
        )
    }

    @Test
    fun `short outages stay quiet`() {
        assertFalse(
            RestorationNotifyPolicy.shouldNotify(
                durationMs = RestorationNotifyPolicy.MinDurationMs - 1L,
                evidence = VpnRestorationTracker.EvidenceProcessDeath,
            ),
        )
    }

    @Test
    fun `non process death evidence never surfaces`() {
        assertFalse(
            RestorationNotifyPolicy.shouldNotify(
                durationMs = 60 * 60_000L,
                evidence = "detection",
            ),
        )
    }

    @Test
    fun `tracker returns the closed episode measurement`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val settings = VpnSettingsStore(context)
        settings.setVpnDesiredConnected(true)
        settings.setVpnSessionWasConnected(true)
        val deathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)

        val episode = VpnRestorationTracker.noteTunnelConnected(context, deathAt + 43 * 60_000L)

        assertNotNull(episode)
        assertEquals(43 * 60_000L, episode!!.durationMs)
        assertEquals(VpnRestorationTracker.EvidenceProcessDeath, episode.evidence)
    }

    @Test
    fun `tracker returns null when nothing was open`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())

        assertNull(VpnRestorationTracker.noteTunnelConnected(context, 1_700_000_000_000L))
    }
}
