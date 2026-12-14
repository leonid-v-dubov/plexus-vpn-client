package ing.plexus.vpn.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Opportunistic direct-baseline scheduler. The measurement itself is allowed
 * only while the tunnel is down; this controller owns the lifecycle windows and
 * makes repeated foreground/state notifications idempotent instead of restarting
 * the download each time. */
class ProviderBaselineController(
    private val scope: CoroutineScope,
    private val currentNetworkKey: () -> String,
    private val networkAllowsBaseline: () -> Boolean,
    private val cachedBaselineMbps: (String) -> Double?,
    private val saveBaselineMbps: (String, Double) -> Unit,
    private val measureMbps: suspend () -> Double,
    private val tunnelActive: () -> Boolean,
    private val onBaseline: (String, Double?) -> Unit,
) {
    private var job: Job? = null
    private var jobNetworkKey: String? = null
    private var generation = 0

    fun refresh() {
        val networkKey = currentNetworkKey()
        val cached = cachedBaselineMbps(networkKey)
        onBaseline(networkKey, cached)
        val eligible = cached == null && !tunnelActive() && networkAllowsBaseline()
        if (!eligible) {
            cancel()
            return
        }
        if (job?.isActive == true && jobNetworkKey == networkKey) return

        cancel()
        val startGeneration = generation
        jobNetworkKey = networkKey
        job = scope.launch {
            val measured = try {
                measureMbps()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (measured != null &&
                startGeneration == generation &&
                currentNetworkKey() == networkKey &&
                networkAllowsBaseline() &&
                !tunnelActive()
            ) {
                saveBaselineMbps(networkKey, measured)
                onBaseline(networkKey, measured)
            }
        }
    }

    fun cancel() {
        generation++
        jobNetworkKey = null
        job?.cancel()
        job = null
    }
}
