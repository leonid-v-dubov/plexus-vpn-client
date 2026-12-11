package ing.plexus.vpn.vkturnharvest

import android.content.Context

/**
 * Tries the primary harvester first and uses the browser fallback only when
 * the primary proves that the API chain itself is unavailable or challenged.
 *
 * The intended wiring is `primary = HttpVkTurnHarvester()` and
 * `fallback = WebViewVkTurnHarvester()`. Network and timeout failures are not
 * retried in the browser because a browser cannot repair dead connectivity.
 */
class FallbackVkTurnHarvester(
    private val primary: VkTurnHarvester,
    private val fallback: VkTurnHarvester,
    private val primaryTimeoutCapMs: Long = 10_000,
    private val nanoTime: () -> Long = System::nanoTime,
) : VkTurnHarvester {
    override suspend fun harvest(context: Context, timeoutMs: Long): HarvestOutcome {
        val startedNanos = nanoTime()
        val primaryOutcome = primary.harvest(context, minOf(timeoutMs, primaryTimeoutCapMs))
        if (primaryOutcome is HarvestOutcome.Success) {
            return primaryOutcome
        }
        return when (primaryOutcome) {
            is HarvestOutcome.Failure.AntiBot,
            is HarvestOutcome.Failure.ChainBroken,
            -> {
                val elapsedMs = ((nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
                val remainingMs = timeoutMs - elapsedMs
                if (remainingMs <= 0L) primaryOutcome else fallback.harvest(context, remainingMs)
            }
            is HarvestOutcome.Failure.Network,
            is HarvestOutcome.Failure.Timeout,
            -> primaryOutcome
        }
    }
}
