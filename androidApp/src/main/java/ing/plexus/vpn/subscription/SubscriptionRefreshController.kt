package ing.plexus.vpn.subscription

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.isTunnelActive
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.core.subscription.LegacySubscriptionRepository
import ing.plexus.vpn.core.subscription.SubscriptionError
import ing.plexus.vpn.settings.VpnSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the subscription refresh cascade: the hourly staleness loop, the
 *  manual refresh with its user-facing notice, and the tunnel-failure
 *  recovery cascade with exponential backoff. Throttle lane changes
 *  invalidate cached endpoint ports, so a total tunnel failure refreshes
 *  immediately and retries with backoff; a successful refresh reconnects
 *  the tunnel. All cadence and error-classification decisions live here so
 *  the backoff logic is testable without the activity lifecycle. */
class SubscriptionRefreshController(
    private val scope: CoroutineScope,
    private val repository: LegacySubscriptionRepository,
    private val settingsStore: VpnSettingsStore,
    private val subscriptionProvider: () -> SubscriptionSnapshot?,
    private val onSubscriptionChanged: (SubscriptionSnapshot?) -> Unit,
    private val tunnelPhase: () -> ConnectionPhase?,
    private val beginVpnConsent: () -> Unit,
    private val connectTunnel: () -> Unit,
    private val effectiveSplitTunnelDomains: () -> List<String>,
    private val reconcileSplitTunnelSync: () -> Unit,
    private val provisionVkturnDevicePeer: (SubscriptionSnapshot?) -> Unit,
    private val nightSaverActive: () -> Boolean,
    private val onNotifyRefreshOutcome: (sameContent: Boolean) -> Unit,
) {

    var refreshing by mutableStateOf(false)
        private set
    var refreshError by mutableStateOf<SubscriptionError?>(null)
        private set
    var dismissedRefreshError by mutableStateOf<SubscriptionError?>(null)
        private set

    private var refreshLoopJob: kotlinx.coroutines.Job? = null

    fun dismissRefreshNotice() {
        dismissedRefreshError = refreshError
    }

    fun clearErrors() {
        refreshError = null
        dismissedRefreshError = null
    }

    /** A working tunnel proves the network is back, so a leftover
     *  network-class refresh notice is stale noise. Account/content-class
     *  errors survive: a connect on cached endpoints says nothing about
     *  the account. */
    fun clearNetworkClassError() {
        if (refreshError?.let { isNetworkClassRefreshError(it) } == true) {
            refreshError = null
            dismissedRefreshError = null
        }
    }

    fun startLoop() {
        if (refreshLoopJob?.isActive == true) return
        refreshLoopJob = scope.launch {
            while (isActive) {
                delay(SubscriptionRefreshCheckIntervalMs)
                refreshIfDue()
            }
        }
    }

    fun stopLoop() {
        refreshLoopJob?.cancel()
        refreshLoopJob = null
    }

    fun refreshIfDue() {
        val installed = subscriptionProvider() ?: return
        // Versioned client upgrades otherwise wait for the deliberate 24h
        // cache floor before they ever see additive lane CONNECT telemetry.
        // The migration bypasses the ordinary six-hour gate once, then uses
        // its own short retry gate until the refreshed cache itself proves the
        // additive marker. That evidence-based completion cannot be consumed
        // by a refresh racing the server/probe rollout.
        val laneTelemetryMigrationDue = LaneTelemetryMigrationPolicy.refreshDue(installed.endpoints)
        if (installed.endpoints.isNotEmpty() && !repository.refreshDue(installed) && !laneTelemetryMigrationDue) return
        if (refreshing) return
        val now = System.currentTimeMillis()
        val lastAttempt = settingsStore.automaticSubscriptionRefreshAttemptAt()
        val lastMigrationAttempt = settingsStore.laneConnectTelemetryMigrationAttemptAt()
        if (automaticRefreshThrottled(lastAttempt, lastMigrationAttempt, now, laneTelemetryMigrationDue)) return
        settingsStore.setAutomaticSubscriptionRefreshAttemptAt(now)
        if (laneTelemetryMigrationDue) {
            settingsStore.setLaneConnectTelemetryMigrationAttemptAt(now)
        }
        refresh()
    }

    fun refreshAfterTunnelFailure() {
        if (subscriptionProvider() == null || refreshing) return
        refreshing = true
        scope.launch {
            var backoffMs = if (nightSaverActive()) {
                NightTunnelFailureRefreshMinBackoffMs
            } else {
                TunnelFailureRefreshMinBackoffMs
            }
            while (isActive && subscriptionProvider() != null && tunnelPhase() == ConnectionPhase.Error) {
                val result = withContext(Dispatchers.IO) { repository.refresh() }
                if (result.success) {
                    onSubscriptionChanged(result.snapshot)
                    provisionVkturnDevicePeer(result.snapshot)
                    refreshError = null
                    dismissedRefreshError = null
                    if (tunnelPhase() == ConnectionPhase.Error) {
                        beginVpnConsent()
                    }
                    break
                }
                // A network-class failure of this background cascade only
                // echoes the tunnel failure that triggered it — the user
                // already sees the network is dead, and the routine refresh
                // cadence (server-driven, floor 24h) owns staleness. Only
                // account/content-class errors carry independent information.
                refreshError = result.error?.takeUnless { isNetworkClassRefreshError(it) }
                if (result.error == SubscriptionError.NoSubscription) {
                    onSubscriptionChanged(null)
                    break
                }
                val sleepMs = if (nightSaverActive()) {
                    backoffMs.coerceAtLeast(NightTunnelFailureRefreshMinBackoffMs)
                } else {
                    backoffMs
                }
                // The backoff can reach tens of minutes, but the tunnel may
                // recover on its own in the meantime (the user connecting
                // another endpoint is the common case). Sleeping blind would
                // keep refreshing true — and the spinner turning — long after
                // the recovery, so the wait is sliced and the loop condition
                // re-evaluated every few seconds.
                var sleptMs = 0L
                while (sleptMs < sleepMs && isActive && subscriptionProvider() != null &&
                    tunnelPhase() == ConnectionPhase.Error
                ) {
                    val sliceMs = (sleepMs - sleptMs).coerceAtMost(TunnelFailureRefreshPollSliceMs)
                    delay(sliceMs)
                    sleptMs += sliceMs
                }
                backoffMs = (backoffMs * 2).coerceAtMost(30 * 60_000L)
            }
            refreshing = false
        }
    }

    fun refresh(notifyUser: Boolean = false, onSuccess: (() -> Unit)? = null) {
        if (refreshing) return
        refreshing = true
        scope.launch {
            val before = subscriptionProvider()
            val previousEffectiveDomains = effectiveSplitTunnelDomains()
            val result = withContext(Dispatchers.IO) { repository.refresh() }
            refreshing = false
            val refreshed = result.snapshot
            if (refreshed != null) onSubscriptionChanged(refreshed)
            val bypassChanged = refreshed != null && effectiveSplitTunnelDomains() != previousEffectiveDomains
            if (result.success) {
                provisionVkturnDevicePeer(refreshed)
                reconcileSplitTunnelSync()
                onSuccess?.invoke()
            }
            // Network-class noise is surfaced only when the user asked for
            // the refresh themselves — background attempts (the daily cadence)
            // fail silently because there is nothing actionable in them.
            refreshError = result.error?.takeUnless {
                !notifyUser && isNetworkClassRefreshError(it)
            }
            if (result.error == SubscriptionError.NoSubscription) {
                onSubscriptionChanged(null)
            }
            if (notifyUser && result.success && refreshed != null) {
                onNotifyRefreshOutcome(sameSubscriptionContent(before, refreshed))
            }
            if (bypassChanged && tunnelPhase()?.isTunnelActive() == true) {
                connectTunnel()
            }
        }
    }

    private fun sameSubscriptionContent(first: SubscriptionSnapshot?, second: SubscriptionSnapshot?): Boolean {
        if (first == null || second == null) return false
        return first.endpoints == second.endpoints &&
            first.bypassDomains == second.bypassDomains &&
            first.bypassV2 == second.bypassV2 &&
            first.splitTunnel == second.splitTunnel
    }

    companion object {
        fun isNetworkClassRefreshError(error: SubscriptionError): Boolean = when (error) {
            SubscriptionError.NetworkUnavailable,
            SubscriptionError.SecureConnectionFailed,
            SubscriptionError.SubscriptionUnavailable,
            -> true
            else -> false
        }

        /** Ordinary automatic refreshes share a six-hour attempt gate. The lane
         * telemetry migration is different: its first foreground attempt must
         * not inherit a pre-upgrade ordinary attempt, otherwise the user-visible
         * ping feature can still look broken for hours after installing the
         * build that understands it. Repeat migration attempts use their own
         * short gate because absence of the additive marker is visible only in
         * the refreshed document itself. Clock skew fails open exactly like the
         * pre-existing ordinary gate. */
        fun automaticRefreshThrottled(
            lastAutomaticAttemptAt: Long,
            lastMigrationAttemptAt: Long,
            now: Long,
            laneTelemetryMigrationDue: Boolean,
        ): Boolean {
            if (laneTelemetryMigrationDue) {
                val sinceMigration = now - lastMigrationAttemptAt
                return lastMigrationAttemptAt > 0L && sinceMigration >= 0L &&
                    sinceMigration < LaneTelemetryMigrationRetryMs
            }
            val sinceAutomatic = now - lastAutomaticAttemptAt
            return lastAutomaticAttemptAt > 0L && sinceAutomatic >= 0L &&
                sinceAutomatic < AutomaticSubscriptionRefreshRetryMs
        }

        const val SubscriptionRefreshCheckIntervalMs = 60L * 60 * 1000
        const val AutomaticSubscriptionRefreshRetryMs = 6L * 60 * 60 * 1000
        const val LaneTelemetryMigrationRetryMs = 15L * 60 * 1000
        const val TunnelFailureRefreshMinBackoffMs = 60_000L
        const val TunnelFailureRefreshPollSliceMs = 4_000L
        const val NightTunnelFailureRefreshMinBackoffMs = 300_000L
    }
}
