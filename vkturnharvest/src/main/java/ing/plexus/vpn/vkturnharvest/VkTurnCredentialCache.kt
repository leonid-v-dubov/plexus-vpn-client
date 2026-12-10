package ing.plexus.vpn.vkturnharvest

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * In-memory credential cache with refresh, invalidation and failure backoffs.
 *
 * Credentials remain in process memory only and are never persisted to files,
 * preferences, logs or diagnostics.
 */
class VkTurnCredentialCache(
    private val harvester: VkTurnHarvester,
    private val nowEpochSec: () -> Long = { System.currentTimeMillis() / 1000 },
    private val refreshAfterSec: Long = 6 * 3600,
    private val expiryMarginSec: Long = 600,
    private val failureBackoffSec: Long = 30,
    private val antiBotBackoffSec: Long = 1800,
    private val minInvalidateAgeSec: Long = 60,
) {
    private val harvestMutex = Mutex()
    private val stateLock = Any()
    private var cachedSuccess: HarvestOutcome.Success? = null
    private var cachedCredentialStale = false
    private var lastFailure: HarvestOutcome.Failure? = null
    private var lastFailureAtEpochSec: Long? = null

    suspend fun credential(context: Context, timeoutMs: Long = 30_000): HarvestOutcome = harvestMutex.withLock {
        val now = nowEpochSec()
        cachedUsable(now)?.let { return@withLock it }
        val backup = backupCredential(now)
        activeFailure(now)?.let { failure ->
            return@withLock backup ?: failure
        }

        val outcome = harvester.harvest(context, timeoutMs)
        when (outcome) {
            is HarvestOutcome.Success -> synchronized(stateLock) {
                cachedSuccess = outcome
                cachedCredentialStale = false
                lastFailure = null
                lastFailureAtEpochSec = null
            }
            is HarvestOutcome.Failure -> synchronized(stateLock) {
                lastFailure = outcome
                lastFailureAtEpochSec = nowEpochSec()
            }
        }
        if (outcome is HarvestOutcome.Failure) {
            backup ?: outcome
        } else {
            outcome
        }
    }

    fun reportAllocationFailure() {
        synchronized(stateLock) {
            val success = cachedSuccess ?: return
            val age = nowEpochSec() - success.credential.harvestedAtEpochSec
            if (age >= minInvalidateAgeSec) {
                cachedCredentialStale = true
            }
        }
    }

    fun clear() {
        synchronized(stateLock) {
            cachedSuccess = null
            cachedCredentialStale = false
            lastFailure = null
            lastFailureAtEpochSec = null
        }
    }

    private fun cachedUsable(now: Long): HarvestOutcome.Success? = synchronized(stateLock) {
        val success = cachedSuccess ?: return@synchronized null
        val credential = success.credential
        val freshEnough = now - credential.harvestedAtEpochSec < refreshAfterSec
        val unexpired = credential.expiresAtEpochSec - now > expiryMarginSec
        if (freshEnough && unexpired && !cachedCredentialStale) success else null
    }

    private fun backupCredential(now: Long): HarvestOutcome.Success? = synchronized(stateLock) {
        val success = cachedSuccess ?: return@synchronized null
        val unexpired = success.credential.expiresAtEpochSec - now > expiryMarginSec
        if (unexpired && !cachedCredentialStale) success else null
    }

    private fun activeFailure(now: Long): HarvestOutcome.Failure? = synchronized(stateLock) {
        val failure = lastFailure ?: return@synchronized null
        val failedAt = lastFailureAtEpochSec ?: return@synchronized null
        val backoff = if (failure is HarvestOutcome.Failure.AntiBot) antiBotBackoffSec else failureBackoffSec
        if (now - failedAt < backoff) failure else null
    }
}

fun VkTurnCredential.toShimCredentialJson(): String = buildJsonObject {
    put("username", JsonPrimitive(username))
    put("credential", JsonPrimitive(credential))
}.toString()
