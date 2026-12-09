package ing.plexus.vpn.vkturnharvest

import android.content.Context

data class VkTurnCredential(
    val urls: List<String>,
    val username: String,
    val credential: String,
    val expiresAtEpochSec: Long,
    val harvestedAtEpochSec: Long,
)

sealed interface HarvestOutcome {
    data class Success(
        val credential: VkTurnCredential,
        val elapsedMs: Long,
    ) : HarvestOutcome

    sealed interface Failure : HarvestOutcome {
        data class AntiBot(val detail: String) : Failure
        data class ChainBroken(val stage: String, val detail: String) : Failure
        data class Network(val cause: String) : Failure
        data class Timeout(val stage: String) : Failure
    }
}

interface VkTurnHarvester {
    /**
     * Runs one WebView-driven harvest. The implementation owns the WebView it
     * creates and destroys it before returning, independently of the outcome.
     */
    suspend fun harvest(context: Context, timeoutMs: Long = 30_000): HarvestOutcome
}
