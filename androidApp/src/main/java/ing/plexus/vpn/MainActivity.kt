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
import ing.plexus.vpn.core.config.XrayConfigCompiler
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.core.subscription.LegacySubscriptionRepository
import ing.plexus.vpn.core.subscription.SubscriptionError
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.ui.ConnectScreenStrings
import ing.plexus.vpn.ui.MainConnectScreen
import ing.plexus.vpn.ui.PlexusVpnTheme
import ing.plexus.vpn.vpn.PendingTunnelStart
import ing.plexus.vpn.vpn.PlexusVpnService
import ing.plexus.vpn.vpn.TunnelErrorCodes
import ing.plexus.vpn.vpn.TunnelRuntime
import ing.plexus.vpn.vpn.TunnelStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val stateMachine = ConnectionStateMachine()
    private lateinit var repository: LegacySubscriptionRepository
    private var snapshot by mutableStateOf(ConnectionSnapshot())
    private var subscription by mutableStateOf<SubscriptionSnapshot?>(null)
    private var errorMessage by mutableStateOf<String?>(null)
    private var showSubscriptionInput by mutableStateOf(true)
    private var importingSubscription by mutableStateOf(false)
    private var refreshingSubscription by mutableStateOf(false)
    private var refreshError by mutableStateOf<SubscriptionError?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            connectTunnel()
        } else {
            stateMachine.failed(null, TunnelErrorCodes.VpnConsentDenied)
            snapshot = stateMachine.snapshot
            errorMessage = connectErrorText(TunnelErrorCodes.VpnConsentDenied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val store = EncryptedSubscriptionStore(applicationContext)
        migrateLegacyPlaintextSubscription(store)
        repository = LegacySubscriptionRepository(
            SubscriptionApi(AndroidSubscriptionTransport()),
            store,
        ) { System.currentTimeMillis() / 1000L }
        subscription = repository.current()
        showSubscriptionInput = subscription == null
        snapshot = TunnelStateBus.lastSnapshot ?: ConnectionSnapshot()
        TunnelStateBus.listener = { serviceSnapshot ->
            mainHandler.post {
                snapshot = serviceSnapshot
                when (serviceSnapshot.phase) {
                    ConnectionPhase.Connected -> errorMessage = null
                    ConnectionPhase.Error -> errorMessage = connectErrorText(serviceSnapshot.error)
                    else -> Unit
                }
            }
        }
        setContent {
            val finland = stringResource(R.string.endpoint_finland)
            val moscow = stringResource(R.string.endpoint_moscow)
            val fallbackProfileTitle = stringResource(R.string.subscription_ready)
            val refreshFailedTemplate = stringResource(R.string.refresh_failed)
            val refreshReason = refreshError?.let { stringResource(subscriptionErrorResource(it)) }
            val currentSubscription = subscription
            val displayEndpoints = currentSubscription?.endpoints.orEmpty().map { endpoint ->
                when (endpoint.title.lowercase()) {
                    "finland" -> endpoint.copy(title = finland)
                    "moscow" -> endpoint.copy(title = moscow)
                    else -> endpoint
                }
            }
            val usedBytes = currentSubscription?.quota?.usedBytes
            val totalBytes = currentSubscription?.quota?.totalBytes
            val quotaText = when {
                usedBytes != null && totalBytes != null -> stringResource(
                    R.string.quota_used,
                    formatBytes(usedBytes),
                    formatBytes(totalBytes),
                )
                usedBytes != null -> stringResource(R.string.quota_used_no_total, formatBytes(usedBytes))
                else -> stringResource(R.string.quota_unavailable)
            }
            val strings = ConnectScreenStrings(
                appName = stringResource(R.string.app_name),
                settings = stringResource(R.string.settings),
                close = stringResource(R.string.close),
                connect = stringResource(R.string.connect),
                connecting = stringResource(R.string.connecting),
                connected = stringResource(R.string.connected),
                stop = stringResource(R.string.stop),
                disconnected = stringResource(R.string.disconnected),
                connectionFailed = stringResource(R.string.connection_failed),
                endpointSummary = stringResource(R.string.endpoint_summary),
                endpointSummaryXhttp = stringResource(R.string.endpoint_summary_xhttp),
                endpointUnsupported = stringResource(R.string.endpoint_unsupported),
                healthUnknown = stringResource(R.string.health_unknown),
                latencyUnknown = stringResource(R.string.latency_unknown),
                quotaUnavailable = stringResource(R.string.quota_unavailable),
                endpointsTitle = stringResource(R.string.endpoints_title),
                noEndpointsYet = stringResource(R.string.no_endpoints_yet),
                subscriptionInputTitle = stringResource(R.string.subscription_input_title),
                subscriptionUrlLabel = stringResource(R.string.subscription_url_label),
                paste = stringResource(R.string.paste),
                importSubscription = stringResource(R.string.import_subscription),
                importing = stringResource(R.string.importing),
                cancel = stringResource(R.string.cancel),
                changeSubscription = stringResource(R.string.change_subscription),
                subscriptionReady = stringResource(R.string.subscription_ready),
                refresh = stringResource(R.string.refresh),
                refreshing = stringResource(R.string.refreshing),
                noSubscription = stringResource(R.string.no_subscription),
            )
            PlexusVpnTheme {
                MainConnectScreen(
                    strings = strings,
                    snapshot = snapshot,
                    errorMessage = errorMessage,
                    endpoints = displayEndpoints,
                    selectedEndpointId = currentSubscription?.selectedEndpointId,
                    showSubscriptionInput = showSubscriptionInput,
                    importingSubscription = importingSubscription,
                    refreshingSubscription = refreshingSubscription,
                    profileTitle = currentSubscription?.profileTitle ?: currentSubscription?.let { fallbackProfileTitle },
                    quotaText = quotaText,
                    refreshNotice = refreshReason?.let { String.format(refreshFailedTemplate, it) },
                    onConnectClick = ::toggleTunnel,
                    onSelectEndpoint = ::selectEndpoint,
                    onImportSubscription = ::importSubscription,
                    onCancelSubscriptionInput = { showSubscriptionInput = false },
                    onChangeSubscription = {
                        errorMessage = null
                        showSubscriptionInput = true
                    },
                    onRefreshSubscription = ::refreshSubscription,
                )
            }
        }
        val installed = subscription
        if (installed != null && (installed.endpoints.isEmpty() || repository.refreshDue(installed))) {
            refreshSubscription()
        }
    }

    override fun onDestroy() {
        TunnelStateBus.listener = null
        scope.cancel()
        super.onDestroy()
    }

    private fun migrateLegacyPlaintextSubscription(store: EncryptedSubscriptionStore) {
        val legacy = File(filesDir, "subscription-url.txt")
        if (!legacy.exists()) return
        runCatching {
            val url = legacy.readText().trim()
            if (url.startsWith("https://") && store.load() == null) {
                store.save(SubscriptionSnapshot(subscriptionUrl = url))
            }
        }
        runCatching { legacy.delete() }
    }

    private fun selectedEndpoint(): Endpoint? {
        val current = subscription ?: return null
        return current.endpoints.firstOrNull { it.id == current.selectedEndpointId }
            ?: current.endpoints.firstOrNull()
    }

    private fun selectEndpoint(endpointId: String) {
        subscription = repository.selectEndpoint(endpointId)
        errorMessage = null
    }

    private fun importSubscription(url: String) {
        if (importingSubscription) return
        importingSubscription = true
        errorMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repository.importSubscription(url) }
            importingSubscription = false
            if (result.success) {
                subscription = result.snapshot
                refreshError = null
                showSubscriptionInput = false
            } else {
                errorMessage = subscriptionErrorText(result.error)
            }
        }
    }

    private fun refreshSubscription() {
        if (refreshingSubscription) return
        refreshingSubscription = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { repository.refresh() }
            refreshingSubscription = false
            if (result.snapshot != null) subscription = result.snapshot
            refreshError = result.error
            if (result.error == SubscriptionError.NoSubscription) {
                showSubscriptionInput = true
            }
        }
    }

    private fun toggleTunnel() {
        when (snapshot.phase) {
            ConnectionPhase.Connected, ConnectionPhase.Connecting, ConnectionPhase.Reconnecting -> {
                startService(Intent(this, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStop))
            }
            else -> {
                val endpoint = selectedEndpoint()
                if (endpoint == null || endpoint.protocol == TransportProtocol.Unsupported) {
                    stateMachine.failed(endpoint?.id, TunnelErrorCodes.NoEndpoints)
                    snapshot = stateMachine.snapshot
                    errorMessage = connectErrorText(TunnelErrorCodes.NoEndpoints)
                    return
                }
                val consent = VpnService.prepare(this)
                if (consent == null) connectTunnel() else vpnConsent.launch(consent)
            }
        }
    }

    private fun connectTunnel() {
        val endpoint = selectedEndpoint()
        if (endpoint == null || endpoint.protocol == TransportProtocol.Unsupported) {
            stateMachine.failed(endpoint?.id, TunnelErrorCodes.NoEndpoints)
            snapshot = stateMachine.snapshot
            errorMessage = connectErrorText(TunnelErrorCodes.NoEndpoints)
            return
        }
        stateMachine.connecting(endpoint.id)
        snapshot = stateMachine.snapshot
        errorMessage = null
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching {
                    val clientConfig = XrayConfigCompiler.clientConfig(endpoint)
                    TunnelRuntime.pendingStart = PendingTunnelStart(endpoint.id, clientConfig)
                }
            }.exceptionOrNull()
            if (failure != null) {
                stateMachine.failed(endpoint.id, TunnelErrorCodes.EndpointConfigInvalid)
                snapshot = stateMachine.snapshot
                errorMessage = connectErrorText(TunnelErrorCodes.EndpointConfigInvalid)
                return@launch
            }
            val intent = Intent(this@MainActivity, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStart)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
    }

    private fun subscriptionErrorResource(error: SubscriptionError): Int = when (error) {
        SubscriptionError.InvalidUrl -> R.string.error_invalid_url
        SubscriptionError.NoSubscription -> R.string.no_subscription
        SubscriptionError.SubscriptionNotFound -> R.string.error_subscription_not_found
        SubscriptionError.SubscriptionRejected -> R.string.error_subscription_rejected
        SubscriptionError.SubscriptionUnavailable -> R.string.error_subscription_unavailable
        SubscriptionError.SecureConnectionFailed -> R.string.error_secure_connection
        SubscriptionError.NetworkUnavailable -> R.string.error_network_unavailable
        SubscriptionError.EmptySubscription -> R.string.error_empty_subscription
        SubscriptionError.InvalidSubscription -> R.string.error_invalid_subscription
        SubscriptionError.StorageUnavailable -> R.string.error_storage_unavailable
    }

    private fun subscriptionErrorText(error: SubscriptionError?): String =
        getString(subscriptionErrorResource(error ?: SubscriptionError.InvalidSubscription))

    private fun connectErrorText(code: String?): String = getString(
        when (code) {
            TunnelErrorCodes.VpnConsentDenied -> R.string.error_vpn_consent
            TunnelErrorCodes.NoEndpoints -> R.string.error_no_endpoints
            TunnelErrorCodes.EndpointConfigInvalid, TunnelErrorCodes.MissingClientConfig -> R.string.error_endpoint_config
            TunnelErrorCodes.VpnEstablishFailed -> R.string.error_vpn_establish
            TunnelErrorCodes.EngineStartFailed -> R.string.error_engine_start
            TunnelErrorCodes.TrafficCheckFailed -> R.string.error_traffic_check
            else -> R.string.error_unexpected
        },
    )

    private fun formatBytes(bytes: Long): String {
        val abs = kotlin.math.abs(bytes.toDouble())
        return when {
            abs >= 1_000_000_000.0 -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1_000_000_000.0)
            abs >= 1_000_000.0 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
            abs >= 1_000.0 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1_000.0)
            else -> "$bytes B"
        }
    }
}
