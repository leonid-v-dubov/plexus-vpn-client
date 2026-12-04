package ing.plexus.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import ing.plexus.vpn.R
import ing.plexus.vpn.core.config.XrayConfigCompiler
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.engine.xray.AndroidXrayTransportEngine
import java.net.HttpURLConnection
import java.net.URL

class PlexusVpnService : VpnService() {
    private val engine = AndroidXrayTransportEngine()
    private val stateMachine = ConnectionStateMachine()
    private var tunnel: ParcelFileDescriptor? = null
    private var endpointId: String? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ActionStop -> stopTunnel()
            else -> startTunnel()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun startTunnel() {
        endpointId = "reality-msk"
        try {
            val rawConfig = TunnelRuntime.pendingClientConfigJson
                ?: throw IllegalStateException("missing client config")
            startForeground(NotificationId, notification())
            val established = Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)
                .addAddress("fd00::2", 128)
                .addDnsServer("1.1.1.1")
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .establish() ?: throw IllegalStateException("VpnService.establish returned null")
            tunnel = established
            val compiled = XrayConfigCompiler.androidTunConfig(rawConfig, established.fd)
            engine.start(EngineStartRequest(compiled) { fd -> protect(fd) })
            stateMachine.connected(endpointId ?: "unknown", System.currentTimeMillis() / 1000)
            publishState()
            verifyTrafficAsync()
        } catch (error: Throwable) {
            runCatching { engine.stop() }
            runCatching { tunnel?.close() }
            tunnel = null
            stateMachine.failed(endpointId, error.javaClass.simpleName)
            publishState()
            stopSelf()
        }
    }

    private fun stopTunnel() {
        runCatching { engine.stop() }
        runCatching { tunnel?.close() }
        tunnel = null
        stateMachine.stopped(endpointId)
        publishState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun publishState() {
        TunnelStateBus.publish(stateMachine.snapshot)
    }

    private fun verifyTrafficAsync() {
        Thread {
            Thread.sleep(1_000)
            val outcome = runCatching {
                val connection = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection
                connection.connectTimeout = 5_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "plexus-vpn-android-proof/0.1")
                try {
                    connection.responseCode
                } finally {
                    connection.disconnect()
                }
            }
            val message = outcome.map { "verification_https_status=$it" }
                .getOrElse { "verification_https_error=${it.javaClass.simpleName}" }
            // Credential-free proof evidence only: no URL, peer id, config, or response body.
            Log.i(ProofLogTag, message)
        }.start()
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
    }
}
