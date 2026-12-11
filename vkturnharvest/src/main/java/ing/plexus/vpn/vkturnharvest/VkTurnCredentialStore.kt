package ing.plexus.vpn.vkturnharvest

/**
 * Encrypted-at-rest persistence seam for harvested credentials and the
 * failure backoff state. Implementations must encrypt with the same Android
 * Keystore AES-GCM discipline as the subscription snapshot store: the
 * credential is bearer material for the TURN pool.
 *
 * Persistence fixes both process restarts and per-session cache
 * reconstruction: the cache is deliberately cheap to construct in the
 * connect path, so reconnects must not cost a fresh harvest.
 */
interface VkTurnCredentialStore {
    fun loadVkturnCredential(): Persisted?
    fun saveVkturnCredentialSuccess(credential: VkTurnCredential)
    fun saveVkturnCredentialFailure(antiBot: Boolean, atEpochSec: Long)
    fun clearVkturnCredential()

    data class Persisted(
        val credential: VkTurnCredential?,
        val failureAntiBot: Boolean?,
        val failureAtEpochSec: Long?,
    )
}
