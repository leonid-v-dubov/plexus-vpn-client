package ing.plexus.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import ing.plexus.vpn.R
import ing.plexus.vpn.core.config.XrayConfigCompiler
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.engine.xray.AndroidXrayTransportEngine
import ing.plexus.vpn.settings.VpnSettingsStore
import java.net.HttpURLConnection
import java.net.URL

class PlexusVpnService : VpnService() {
    private val engine = AndroidXrayTransportEngine()
    private val stateMachine = ConnectionStateMachine()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settingsStore: VpnSettingsStore
    private var splitTunnelSettingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val splitTunnelRestartRunnable = Runnable {
        if (tunnel != null) startTunnel()
    }
    private var tunnel: ParcelFileDescriptor? = null
    private var endpointId: String? = null
    private var generation = 0
    private val debugLogging: Boolean by lazy {
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    override fun onCreate() {
        super.onCreate()
        settingsStore = VpnSettingsStore(applicationContext)
        splitTunnelSettingsListener = settingsStore.registerSplitTunnelChangeListener(::scheduleSplitTunnelRestart)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ActionStop -> stopTunnel()
            else -> startTunnel()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        splitTunnelSettingsListener?.let(settingsStore::unregisterSplitTunnelChangeListener)
        generation++
        closeTunnel()
        TunnelStateBus.hardLockdownEnabled = null
        super.onDestroy()
    }

    private fun startTunnel() {
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        val pending = TunnelRuntime.pendingStart
        endpointId = pending?.endpointId
        generation++
        val startGeneration = generation
        closeTunnel()
        if (pending == null) {
            stateMachine.failed(endpointId, TunnelErrorCodes.MissingClientConfig)
            publishState()
            stopSelf()
            return
        }
        var failureCode = TunnelErrorCodes.Unexpected
        try {
            stateMachine.connecting(pending.endpointId)
            publishState()
            startForeground(NotificationId, notification())
            failureCode = TunnelErrorCodes.VpnEstablishFailed
            val builder = Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)
                .addAddress("fd00::2", 128)
                .addDnsServer("1.1.1.1")
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
            applySplitTunneling(builder)
            val established = builder.establish() ?: throw IllegalStateException("vpn interface unavailable")
            tunnel = established
            TunnelStateBus.hardLockdownEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                isLockdownEnabled
            } else {
                null
            }
            failureCode = TunnelErrorCodes.EngineStartFailed
            val compiled = XrayConfigCompiler.androidTunConfig(pending.clientConfigJson, established.fd)
            engine.start(EngineStartRequest(compiled) { fd -> protect(fd) })
            verifyTrafficAsync(startGeneration)
        } catch (_: Throwable) {
            val preserveBlackhole = tunnel != null && settingsStore.killSwitchEnabled()
            if (preserveBlackhole) {
                runCatching { engine.stop() }
            } else {
                closeTunnel()
            }
            stateMachine.failed(endpointId, failureCode)
            publishState()
            if (!preserveBlackhole) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun applySplitTunneling(builder: Builder) {
        if (!settingsStore.splitTunnelEnabled()) return
        settingsStore.splitTunnelExclusions().forEach { packageName ->
            runCatching { builder.addDisallowedApplication(packageName) }
        }
    }

    private fun scheduleSplitTunnelRestart() {
        if (tunnel == null) return
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        mainHandler.postDelayed(splitTunnelRestartRunnable, SplitTunnelRestartDebounceMs)
    }

    private fun stopTunnel() {
        generation++
        closeTunnel()
        stateMachine.stopped(endpointId)
        publishState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTunnel() {
        runCatching { engine.stop() }
        runCatching { tunnel?.close() }
        tunnel = null
    }

    private fun publishState() {
        TunnelStateBus.publish(stateMachine.snapshot)
    }

    private fun verifyTrafficAsync(startGeneration: Int) {
        Thread {
            val outcome = verifyTraffic()
            mainHandler.post {
                if (startGeneration != generation || tunnel == null) return@post
                if (outcome != null) {
                    stateMachine.connected(endpointId ?: "unknown", System.currentTimeMillis() / 1000)
                    publishState()
                    // Credential-free verification evidence only: no subscription URL,
                    // endpoint address, peer id, config or response body.
                    if (debugLogging) Log.i(ProofLogTag, "verification_https_status=$outcome")
                } else {
                    val preserveBlackhole = settingsStore.killSwitchEnabled()
                    if (preserveBlackhole) {
                        runCatching { engine.stop() }
                    } else {
                        closeTunnel()
                    }
                    stateMachine.failed(endpointId, TunnelErrorCodes.TrafficCheckFailed)
                    publishState()
                    if (debugLogging) Log.i(ProofLogTag, "verification_https_error")
                    if (!preserveBlackhole) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }.start()
    }

    private fun verifyTraffic(): Int? {
        repeat(2) { attempt ->
            if (attempt > 0) Thread.sleep(1_000)
            val outcome = runCatching {
                val connection = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection
                connection.connectTimeout = 5_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "plexus-vpn-android/0.1")
                try {
                    connection.responseCode
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
            if (outcome != null && outcome in 200..399) return outcome
        }
        return null
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NotificationChannelId,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NotificationChannelId)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ActionStart = "ing.plexus.vpn.action.START"
        const val ActionStop = "ing.plexus.vpn.action.STOP"
        private const val NotificationId = 42
        private const val NotificationChannelId = "vpn-status"
        private const val ProofLogTag = "PlexusVpnProof"
        private const val SplitTunnelRestartDebounceMs = 750L
    }
}
