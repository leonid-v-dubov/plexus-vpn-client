package ing.plexus.vpn

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import ing.plexus.vpn.api.AndroidSubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionApi
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.ui.ConnectScreenStrings
import ing.plexus.vpn.ui.MainConnectScreen
import ing.plexus.vpn.ui.PlexusVpnTheme
import ing.plexus.vpn.vpn.PlexusVpnService
import ing.plexus.vpn.vpn.TunnelRuntime
import ing.plexus.vpn.vpn.TunnelStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val stateMachine = ConnectionStateMachine()
    private var snapshot by mutableStateOf(ConnectionSnapshot())
    private var errorMessage by mutableStateOf<String?>(null)
    private var endpointTitle by mutableStateOf<String?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) connectTunnel() else {
            stateMachine.failed("reality-msk", "vpn-consent-denied")
            snapshot = stateMachine.snapshot
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        TunnelStateBus.listener = { serviceSnapshot ->
            mainHandler.post {
                snapshot = serviceSnapshot
                if (serviceSnapshot.phase == ConnectionPhase.Connected) errorMessage = null
            }
        }
        setContent {
            val strings = ConnectScreenStrings(
                appName = stringResource(R.string.app_name),
                settings = stringResource(R.string.settings),
                settingsUnavailable = stringResource(R.string.settings_unavailable),
                close = stringResource(R.string.close),
                connect = stringResource(R.string.connect),
                connecting = stringResource(R.string.connecting),
                connected = stringResource(R.string.connected),
                stop = stringResource(R.string.stop),
                disconnected = stringResource(R.string.disconnected),
                connectionFailed = stringResource(R.string.connection_failed),
                endpointTitle = stringResource(R.string.endpoint_title),
                endpointSummary = stringResource(R.string.endpoint_summary),
                healthUnknown = stringResource(R.string.health_unknown),
                latencyUnknown = stringResource(R.string.latency_unknown),
                quotaSummary = stringResource(R.string.quota_summary),
                noSubscription = stringResource(R.string.no_subscription),
            )
            PlexusVpnTheme {
                MainConnectScreen(
                    strings = strings,
                    snapshot = snapshot,
                    errorMessage = errorMessage,
                    endpointTitle = endpointTitle,
                    onConnectClick = ::toggleTunnel,
                )
            }
        }
    }

    override fun onDestroy() {
        TunnelStateBus.listener = null
        scope.cancel()
        super.onDestroy()
    }

    private fun toggleTunnel() {
        when (snapshot.phase) {
            ConnectionPhase.Connected, ConnectionPhase.Connecting, ConnectionPhase.Reconnecting -> {
                startService(Intent(this, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStop))
            }
            else -> {
                val consent = VpnService.prepare(this)
                if (consent == null) connectTunnel() else vpnConsent.launch(consent)
            }
        }
    }

    private fun connectTunnel() {
        stateMachine.connecting("reality-msk")
        snapshot = stateMachine.snapshot
        errorMessage = null
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching {
                    val subscriptionUrl = File(filesDir, "subscription-url.txt").readText().trim()
                    require(subscriptionUrl.isNotEmpty()) { "empty subscription" }
                    val body = SubscriptionApi(AndroidSubscriptionTransport()).fetchFullClientConfigs(subscriptionUrl)
                    val configs = JSONArray(body)
                    require(configs.length() > 0) { "empty config list" }
                    val selected = if (configs.length() > 1) configs.getJSONObject(1) else configs.getJSONObject(0)
                    withContext(Dispatchers.Main) {
                        endpointTitle = selected.optString("remarks").substringBefore(" · ").ifBlank { null }
                    }
                    TunnelRuntime.pendingClientConfigJson = selected.toString()
                }
            }.exceptionOrNull()
            if (failure != null) {
                stateMachine.failed("reality-msk", failure.javaClass.simpleName)
                snapshot = stateMachine.snapshot
                errorMessage = getString(R.string.no_subscription)
                return@launch
            }
            startService(Intent(this@MainActivity, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStart))
        }
    }
}
