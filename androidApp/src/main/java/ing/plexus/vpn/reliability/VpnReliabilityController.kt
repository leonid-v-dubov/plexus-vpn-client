package ing.plexus.vpn.reliability

import android.content.Context
import android.content.Intent
import android.os.Build
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.settings.VpnSettingsStore
import ing.plexus.vpn.vpn.NightSaverController
import ing.plexus.vpn.vpn.PlexusVpnService
import ing.plexus.vpn.vpn.TunnelRuntime
import ing.plexus.vpn.vpn.TunnelStateBus

/** Owns durable user intent and recovery scheduling. The service may die before
 * it can write anything, so every transition that expresses user intent is committed
 * synchronously before the corresponding start/stop command is issued. */
object VpnReliabilityController {
    private const val PrefsName = "vpn_reliability"
    private const val KeyRestoreAttempts = "restore_attempts"
    private const val KeyNextRestoreAt = "next_restore_at"

    fun markConnectRequested(context: Context) {
        val settingsStore = VpnSettingsStore(context)
        settingsStore.setVpnPauseUntil(null)
        settingsStore.setVpnDesiredConnected(true)
        resetRetryState(context)
        VpnReliabilityScheduler.cancelRestore(context)
        syncReliabilitySchedulers(context)
    }

    fun markUserDisconnected(context: Context) {
        val settingsStore = VpnSettingsStore(context)
        settingsStore.setVpnPauseUntil(null)
        settingsStore.setVpnDesiredConnected(false)
        settingsStore.setVpnSessionWasConnected(false)
        VpnRestorationTracker.discardEpisode(context)
        // an explicit disconnect settles any pending reserve-channel consent
        // decision — prompting a user who switched the tunnel off would be noise
        settingsStore.clearVkturnConsentPending()
        ing.plexus.vpn.vkturn.VkturnConsentNotifier(context).cancel()
        resetRetryState(context)
        VpnReliabilityScheduler.cancelRestore(context)
        syncReliabilitySchedulers(context)
    }

    /** Pause is not a pass-through tunnel: the VPN interface is genuinely down,
     * while durable desired state remains connected so the one-shot resume job
     * can restore it after the user-selected interruption. */
    fun markPaused(context: Context, pauseUntilEpochMs: Long) {
        val now = System.currentTimeMillis()
        if (pauseUntilEpochMs <= now) return
        val settingsStore = VpnSettingsStore(context)
        settingsStore.setVpnDesiredConnected(true)
        settingsStore.setVpnPauseUntil(pauseUntilEpochMs)
        VpnRestorationTracker.discardEpisode(context)
        resetRetryState(context)
        VpnReliabilityScheduler.scheduleRestore(context, pauseUntilEpochMs - now)
        syncReliabilitySchedulers(context)
        DiagnosticLog(context).basic(
            "reliability.pause",
            "durationSec" to (pauseUntilEpochMs - now) / 1000L,
        )
    }

    fun markConnected(context: Context) {
        val settingsStore = VpnSettingsStore(context)
        // Do not infer desired state from connectivity here: speed-test measurement
        // tunnels also pass through this callback while deliberately remaining
        // ephemeral. Only the explicit user-connect path may set the desired bit.
        settingsStore.setVpnSessionWasConnected(true)
        settingsStore.setVpnPauseUntil(null)
        val episode = VpnRestorationTracker.noteTunnelConnected(context)
        if (episode != null && RestorationNotifyPolicy.shouldNotify(episode.durationMs, episode.evidence)) {
            runCatching { RestorationNotifier(context).notifyRestored(episode.durationMs) }
        }
        resetRetryState(context)
        VpnReliabilityScheduler.cancelRestore(context)
        syncReliabilitySchedulers(context)
    }

    fun markConnectFailure(context: Context) {
        val settingsStore = VpnSettingsStore(context)
        if (!settingsStore.vpnDesiredConnected()) return
        if (!settingsStore.vpnSessionWasConnected()) return
        if (settingsStore.vpnPauseUntil() > System.currentTimeMillis()) return
        val attempts = preferences(context).getInt(KeyRestoreAttempts, 0) + 1
        val night = NightSaverController(context, settingsStore).activeNow()
        val delayMs = VpnRestorePlanner.retryDelayMs(attempts, night)
        val nextAt = System.currentTimeMillis() + delayMs
        preferences(context).edit()
            .putInt(KeyRestoreAttempts, attempts)
            .putLong(KeyNextRestoreAt, nextAt)
            .commit()
        DiagnosticLog(context).basic(
            "reliability.restore.scheduled",
            "source" to "connect-failure",
            "attempt" to attempts,
            "delaySec" to delayMs / 1000L,
        )
        VpnReliabilityScheduler.scheduleRestore(context, delayMs)
    }

    /** Keeps the periodic local checkers aligned with durable intent. Explicit-off
     * state must not burn even batched job wakeups; connected/paused state keeps
     * them as a fallback because OEM process death cannot run app code by itself.
     * The JobScheduler watchdog is the cross-OEM floor; the deadman exact alarm
     * is the deep-idle path that survives both job deferral and process death. */
    fun syncReliabilitySchedulers(context: Context) {
        val settingsStore = VpnSettingsStore(context)
        val needed = (settingsStore.vpnDesiredConnected() && settingsStore.vpnSessionWasConnected()) ||
            settingsStore.vpnPauseUntil() > System.currentTimeMillis()
        if (needed) {
            VpnReliabilityScheduler.ensureWatchdog(context)
            VpnReliabilityScheduler.ensureDeadman(context)
        } else {
            VpnReliabilityScheduler.cancelWatchdog(context)
            VpnReliabilityScheduler.cancelDeadman(context)
        }
    }

    /** Evaluates durable intent from a job/process-start trigger. The job itself
     * does not probe the network; it only recreates the memory handoff and starts
     * the foreground VPN service when the user wanted the tunnel to be on. */
    fun evaluate(context: Context, source: String) {
        val diagnostics = DiagnosticLog(context)
        val settingsStore = VpnSettingsStore(context)
        val now = System.currentTimeMillis()
        val pauseUntil = settingsStore.vpnPauseUntil()
        if (pauseUntil in 1..now) settingsStore.setVpnPauseUntil(null)
        syncReliabilitySchedulers(context)
        val preliminary = VpnRestorePlanner.preConfigDecision(
            nowEpochMs = now,
            desiredConnected = settingsStore.vpnDesiredConnected(),
            pauseUntilEpochMs = pauseUntil,
            tunnelActive = tunnelLooksActive(),
            nextRestoreAtEpochMs = preferences(context).getLong(KeyNextRestoreAt, 0L),
            sessionWasConnected = settingsStore.vpnSessionWasConnected(),
            physicalNetworkPresent = !AndroidNetworkIdentityProvider(context).isOffline(),
        )
        if (preliminary != null) {
            if (preliminary == VpnRestorePlanner.Decision.SkipAlreadyActive) resetRetryState(context)
            // A consumed or dropped one-shot resume job must not strand the pause:
            // re-arming for the remaining interval keeps the timed resume exact.
            if (preliminary == VpnRestorePlanner.Decision.SkipPaused && pauseUntil > now) {
                VpnReliabilityScheduler.scheduleRestore(context, pauseUntil - now)
            }
            // The deadline-forced job that woke this evaluation is consumed by
            // running; while still offline a fresh network-gated restore is the
            // only wakeup that can fire the moment any physical network exists.
            if (preliminary == VpnRestorePlanner.Decision.SkipOffline) {
                VpnReliabilityScheduler.scheduleRestore(context, 0L)
            }
            diagnostics.verbose(
                "reliability.restore.skip",
                "source" to source,
                "reason" to skipReason(preliminary),
            )
            return
        }
        val pending = TunnelStartRestorer.pendingStart(context)
        if (pending == null) {
            preferences(context).edit()
                .putLong(KeyNextRestoreAt, now + VpnRestorePlanner.NoConfigRetryMs)
                .commit()
            diagnostics.basic("reliability.restore.skip", "source" to source, "reason" to "no-config")
            return
        }
        TunnelRuntime.pendingStart = pending
        val intent = Intent(context, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStart)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.isSuccess
        diagnostics.basic(
            "reliability.restore.start",
            "source" to source,
            "success" to started,
        )
        if (!started) {
            TunnelRuntime.pendingStart = null
            markConnectFailure(context)
        }
    }

    private fun skipReason(decision: VpnRestorePlanner.Decision): String = when (decision) {
        VpnRestorePlanner.Decision.SkipDesiredOff -> "desired-off"
        VpnRestorePlanner.Decision.SkipPaused -> "paused"
        VpnRestorePlanner.Decision.SkipAlreadyActive -> "already-active"
        VpnRestorePlanner.Decision.SkipBackoff -> "backoff"
        VpnRestorePlanner.Decision.SkipNeverConnected -> "never-connected"
        VpnRestorePlanner.Decision.SkipNoConfig -> "no-config"
        VpnRestorePlanner.Decision.SkipOffline -> "offline"
        VpnRestorePlanner.Decision.Start -> "start"
    }

    private fun tunnelLooksActive(): Boolean = when (TunnelStateBus.lastSnapshot?.phase) {
        ConnectionPhase.Selecting,
        ConnectionPhase.Connecting,
        ConnectionPhase.Connected,
        ConnectionPhase.Degraded,
        ConnectionPhase.Reconnecting,
        -> true
        else -> false
    }

    private fun resetRetryState(context: Context) {
        preferences(context).edit()
            .remove(KeyRestoreAttempts)
            .remove(KeyNextRestoreAt)
            .commit()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PrefsName, Context.MODE_PRIVATE)
}
