package ing.plexus.vpn.vkturnharvest

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FallbackVkTurnHarvesterTest {
    private class FakeHarvester(
        private val outcome: HarvestOutcome,
        private val advanceNanos: Long = 0,
        private val clock: (() -> Unit)? = null,
    ) : VkTurnHarvester {
        val timeouts = mutableListOf<Long>()
        var calls = 0

        override suspend fun harvest(context: Context, timeoutMs: Long): HarvestOutcome {
            calls += 1
            timeouts += timeoutMs
            clock?.invoke()
            return outcome
        }
    }

    private val context = ContextWrapper(null)
    private val success = HarvestOutcome.Success(
        VkTurnCredential(listOf("turn:192.0.2.1:19302"), "4102444800:user", "credential", 4_102_444_800, 1),
        12,
    )

    @Test
    fun `success does not call fallback and primary timeout is capped`() = runBlocking {
        val primary = FakeHarvester(success)
        val fallback = FakeHarvester(HarvestOutcome.Failure.ChainBroken("fallback", "unused"))

        val outcome = FallbackVkTurnHarvester(primary, fallback).harvest(context, 30_000)

        assertEquals(success, outcome)
        assertEquals(listOf(10_000L), primary.timeouts)
        assertEquals(0, fallback.calls)
    }

    @Test
    fun `anti bot and chain broken use fallback with remaining budget`() = runBlocking {
        var now = 1_000_000_000L
        val advance = { now += 2_000_000_000L }
        listOf(
            HarvestOutcome.Failure.AntiBot("auth-guest: challenge-response"),
            HarvestOutcome.Failure.ChainBroken("auth-guest", "api-error-unknown"),
        ).forEach { primaryFailure ->
            val primary = FakeHarvester(primaryFailure, clock = advance)
            val fallbackOutcome = HarvestOutcome.Failure.ChainBroken("fallback-stage", "fallback-detail")
            val fallback = FakeHarvester(fallbackOutcome)
            val composite = FallbackVkTurnHarvester(primary, fallback, nanoTime = { now })

            val outcome = composite.harvest(context, 30_000)

            assertEquals(fallbackOutcome, outcome)
            assertEquals(1, fallback.calls)
            assertEquals(listOf(28_000L), fallback.timeouts)
        }
    }

    @Test
    fun `network and timeout failures do not use fallback`() = runBlocking {
        listOf(
            HarvestOutcome.Failure.Network("auth-guest: IOException"),
            HarvestOutcome.Failure.Timeout("auth-guest"),
        ).forEach { failure ->
            val primary = FakeHarvester(failure)
            val fallback = FakeHarvester(success)

            val outcome = FallbackVkTurnHarvester(primary, fallback).harvest(context, 30_000)

            assertEquals(failure, outcome)
            assertEquals(0, fallback.calls)
        }
    }

    @Test
    fun `expired budget returns primary failure`() = runBlocking {
        var now = 1_000_000_000L
        val primary = FakeHarvester(
            HarvestOutcome.Failure.AntiBot("auth-guest: challenge-response"),
            clock = { now += 11_000_000_000L },
        )
        val fallback = FakeHarvester(success)

        val outcome = FallbackVkTurnHarvester(primary, fallback, nanoTime = { now }).harvest(context, 10_000)

        assertEquals(HarvestOutcome.Failure.AntiBot("auth-guest: challenge-response"), outcome)
        assertEquals(0, fallback.calls)
    }
}
