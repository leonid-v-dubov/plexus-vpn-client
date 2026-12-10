package ing.plexus.vpn.vkturnharvest

import android.content.Context
import ing.plexus.vpn.vkturnharvest.internal.HttpHarvestChain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** HTTP-only implementation of the VK TURN credential harvest chain. */
class HttpVkTurnHarvester(
    private val transport: HarvestHttpTransport = UrlConnectionHarvestTransport(),
) : VkTurnHarvester {
    override suspend fun harvest(context: Context, timeoutMs: Long): HarvestOutcome = harvest(timeoutMs)

    suspend fun harvest(timeoutMs: Long = 15_000): HarvestOutcome {
        val boundedTimeoutMs = timeoutMs.coerceAtLeast(1L)
        val startedNanos = System.nanoTime()
        val deadlineNanos = startedNanos + boundedTimeoutMs * 1_000_000L
        val chain = HttpHarvestChain(transport)
        return withTimeoutOrNull(boundedTimeoutMs) {
            runInterruptible(Dispatchers.IO) {
                chain.harvest(deadlineNanos, startedNanos)
            }
        } ?: HarvestOutcome.Failure.Timeout(chain.currentStage)
    }
}
