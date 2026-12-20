package ing.plexus.vpn.reliability

import android.app.ApplicationExitInfo
import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.settings.VpnSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VpnRestorationTrackerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun eligibleContext(): FakeAndroidContext {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val settings = VpnSettingsStore(context)
        settings.setVpnDesiredConnected(true)
        settings.setVpnSessionWasConnected(true)
        return context
    }

    @Test
    fun `death to verified tunnel closes the episode with the death-time clock`() {
        val context = eligibleContext()
        val deathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)

        VpnRestorationTracker.noteTunnelConnected(context, deathAt + 43 * 60_000L)

        val snapshot = VpnRestorationTracker.snapshot(context)
        assertEquals(1, snapshot.episodeCount)
        assertEquals(43 * 60_000L, snapshot.longestMs)
        assertEquals(1, snapshot.bucketCounts.getValue("gte30m"))
        assertEquals(0L, snapshot.openEpisodeOpenedAt)
    }

    @Test
    fun `completion is written to the diagnostic ring with bucket evidence`() {
        val context = eligibleContext()
        val deathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)
        VpnRestorationTracker.noteTunnelConnected(context, deathAt + 7 * 60_000L)

        val export = File(temporaryFolder.newFolder(), "export.txt")
        assertTrue(DiagnosticLog(context).exportTo(export))
        val text = export.readText()
        assertTrue(text.contains("reliability.restoration.completed"))
        assertTrue(text.contains("bucket=5to15m"))
        assertTrue(text.contains("evidence=processdeath"))
    }

    @Test
    fun `first death wins when the restoring process dies again`() {
        val context = eligibleContext()
        val firstDeathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, firstDeathAt, ApplicationExitInfo.REASON_OTHER)
        VpnRestorationTracker.noteProcessDeath(context, firstDeathAt + 10 * 60_000L, ApplicationExitInfo.REASON_OTHER)

        VpnRestorationTracker.noteTunnelConnected(context, firstDeathAt + 25 * 60_000L)

        val snapshot = VpnRestorationTracker.snapshot(context)
        assertEquals(1, snapshot.episodeCount)
        assertEquals(25 * 60_000L, snapshot.longestMs)
        assertEquals(1, snapshot.bucketCounts.getValue("15to30m"))
    }

    @Test
    fun `no episode opens without durable desired state`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        VpnSettingsStore(context).setVpnSessionWasConnected(true)

        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_OTHER)

        assertEquals(0L, VpnRestorationTracker.snapshot(context).openEpisodeOpenedAt)
    }

    @Test
    fun `no episode opens for a session that never connected`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        VpnSettingsStore(context).setVpnDesiredConnected(true)

        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_OTHER)

        assertEquals(0L, VpnRestorationTracker.snapshot(context).openEpisodeOpenedAt)
    }

    @Test
    fun `active pause suppresses episode opening`() {
        val context = eligibleContext()
        VpnSettingsStore(context).setVpnPauseUntil(System.currentTimeMillis() + 30 * 60_000L)

        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_OTHER)

        assertEquals(0L, VpnRestorationTracker.snapshot(context).openEpisodeOpenedAt)
    }

    @Test
    fun `user caused stops do not open episodes`() {
        val context = eligibleContext()

        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_USER_STOPPED)
        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_USER_REQUESTED)

        assertEquals(0L, VpnRestorationTracker.snapshot(context).openEpisodeOpenedAt)
    }

    @Test
    fun `crashes and oem kills do open episodes`() {
        val context = eligibleContext()
        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_CRASH)
        assertTrue(VpnRestorationTracker.snapshot(context).openEpisodeOpenedAt > 0L)

        val second = eligibleContext()
        VpnRestorationTracker.noteProcessDeath(second, 1_700_000_000_000L, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)
        assertTrue(VpnRestorationTracker.snapshot(second).openEpisodeOpenedAt > 0L)
    }

    @Test
    fun `discard drops the episode without recording a completion`() {
        val context = eligibleContext()
        VpnRestorationTracker.noteProcessDeath(context, 1_700_000_000_000L, ApplicationExitInfo.REASON_OTHER)

        VpnRestorationTracker.discardEpisode(context)
        VpnRestorationTracker.noteTunnelConnected(context, 1_700_000_000_000L + 60_000L)

        val snapshot = VpnRestorationTracker.snapshot(context)
        assertEquals(0, snapshot.episodeCount)
        assertEquals(0L, snapshot.openEpisodeOpenedAt)
    }

    @Test
    fun `connect without an open episode records nothing`() {
        val context = eligibleContext()

        VpnRestorationTracker.noteTunnelConnected(context, 1_700_000_000_000L)

        assertEquals(0, VpnRestorationTracker.snapshot(context).episodeCount)
    }

    @Test
    fun `negative clock skew clamps to zero instead of dropping the episode`() {
        val context = eligibleContext()
        val deathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)

        VpnRestorationTracker.noteTunnelConnected(context, deathAt - 5_000L)

        val snapshot = VpnRestorationTracker.snapshot(context)
        assertEquals(1, snapshot.episodeCount)
        assertEquals(1, snapshot.bucketCounts.getValue("lt1m"))
    }

    @Test
    fun `histogram accumulates across episodes`() {
        val context = eligibleContext()
        val base = 1_700_000_000_000L
        repeat(3) { index ->
            val deathAt = base + index * 3_600_000L
            VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)
            VpnRestorationTracker.noteTunnelConnected(context, deathAt + 2 * 60_000L)
        }

        val snapshot = VpnRestorationTracker.snapshot(context)
        assertEquals(3, snapshot.episodeCount)
        assertEquals(3, snapshot.bucketCounts.getValue("1to5m"))
        assertEquals(2 * 60_000L, snapshot.longestMs)
    }

    @Test
    fun `bucket boundaries are exact`() {
        assertEquals("lt1m", RestorationBuckets.bucketFor(0L))
        assertEquals("lt1m", RestorationBuckets.bucketFor(59_999L))
        assertEquals("1to5m", RestorationBuckets.bucketFor(60_000L))
        assertEquals("1to5m", RestorationBuckets.bucketFor(5 * 60_000L - 1))
        assertEquals("5to15m", RestorationBuckets.bucketFor(5 * 60_000L))
        assertEquals("15to30m", RestorationBuckets.bucketFor(15 * 60_000L))
        assertEquals("gte30m", RestorationBuckets.bucketFor(30 * 60_000L))
        assertEquals("gte30m", RestorationBuckets.bucketFor(24 * 3_600_000L))
    }

    @Test
    fun `episodes do not leak user data into the ring`() {
        val context = eligibleContext()
        val deathAt = 1_700_000_000_000L
        VpnRestorationTracker.noteProcessDeath(context, deathAt, ApplicationExitInfo.REASON_OTHER)
        VpnRestorationTracker.noteTunnelConnected(context, deathAt + 60_000L)

        val export = File(temporaryFolder.newFolder(), "export.txt")
        assertTrue(DiagnosticLog(context).exportTo(export))
        val lines = export.readLines().filter { it.contains("reliability.restoration.completed") }
        assertEquals(1, lines.size)
        assertFalse(lines.single().contains("ing.plexus.vpn.test"))
    }
}
