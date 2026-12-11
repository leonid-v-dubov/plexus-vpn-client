package ing.plexus.vpn.vkturnharvest

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class HttpVkTurnHarvesterLiveTest {
    @Test
    fun `live http harvest returns a usable shaped credential`() = runBlocking {
        assumeTrue(System.getenv("VKTURN_LIVE") == "1")

        val outcome = HttpVkTurnHarvester().harvest(20_000)

        assertTrue("live harvest failed: $outcome", outcome is HarvestOutcome.Success)
        val success = outcome as HarvestOutcome.Success
        val remainingSec = success.credential.expiresAtEpochSec - System.currentTimeMillis() / 1000L
        println(
            "live harvest ok: elapsedMs=${success.elapsedMs}, " +
                "urls=${success.credential.urls.size}, remainingSec=$remainingSec",
        )
        assertTrue(success.credential.urls.isNotEmpty())
        assertTrue(remainingSec > 0)
    }
}
