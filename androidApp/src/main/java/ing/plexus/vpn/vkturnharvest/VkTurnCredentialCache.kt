package ing.plexus.vpn.vkturnharvest

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Credential cache with refresh, invalidation and failure backoffs.
 *
 * When a [store] is given, harvested credentials and the failure backoff
 * state survive process death and per-session cache reconstruction through
 * the encrypted store; without one the cache degrades to memory-only. The
 * stale flag stays session-scoped on purpose: allocation failure evidence
 * may be local network flakiness, so a restored credential earns one fresh
 * attempt before re-poisoning. Nothing is ever written to logs or
 * diagnostics, and a failing store must never break the connect path.
 */
class VkTurnCredentialCache(
    private val harvester: VkTurnHarvester,
    private val store: VkTurnCredentialStore? = null,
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
    private var hydrated = false

    suspend fun credential(context: Context, timeoutMs: Long = 30_000): HarvestOutcome = harvestMutex.withLock {
        hydrate()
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
                runCatching { store?.saveVkturnCredentialSuccess(outcome.credential) }
            }
            is HarvestOutcome.Failure -> synchronized(stateLock) {
                val failedAt = nowEpochSec()
                lastFailure = outcome
                lastFailureAtEpochSec = failedAt
                runCatching {
                    store?.saveVkturnCredentialFailure(outcome is HarvestOutcome.Failure.AntiBot, failedAt)
                }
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
            hydrated = true
        }
        runCatching { store?.clearVkturnCredential() }
    }

    /** One-shot restore of the persisted state into memory. A credential
     *  past the refresh window still hydrates: the regular freshness and
     *  expiry checks decide what it is good for, and the backup path can
     *  keep a dying-but-unexpired credential useful across a restart. */
    private fun hydrate() {
        val persister = store ?: return
        synchronized(stateLock) {
            if (hydrated) return
            hydrated = true
        }
        val persisted = runCatching { persister.loadVkturnCredential() }.getOrNull() ?: return
        synchronized(stateLock) {
            if (cachedSuccess == null && persisted.credential != null) {
                cachedSuccess = HarvestOutcome.Success(persisted.credential, elapsedMs = 0)
            }
            val antiBot = persisted.failureAntiBot
            val failedAt = persisted.failureAtEpochSec
            if (lastFailure == null && antiBot != null && failedAt != null) {
                lastFailure = if (antiBot) {
                    HarvestOutcome.Failure.AntiBot("persisted")
                } else {
                    HarvestOutcome.Failure.Network("persisted")
                }
                lastFailureAtEpochSec = failedAt
            }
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
