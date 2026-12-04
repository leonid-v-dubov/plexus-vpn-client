package ing.plexus.vpn

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowInsetsControllerCompat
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
import ing.plexus.vpn.platform.AndroidCapabilityMatrix
import ing.plexus.vpn.settings.VpnSettingsStore
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.ui.ConnectScreenStrings
import ing.plexus.vpn.ui.MainConnectScreen
import ing.plexus.vpn.ui.PlexusLanguage
import ing.plexus.vpn.ui.PlexusThemeMode
import ing.plexus.vpn.ui.PlexusVpnTheme
import ing.plexus.vpn.ui.SettingsPage
import ing.plexus.vpn.ui.SettingsScreen
import ing.plexus.vpn.ui.SettingsScreenStrings
import ing.plexus.vpn.ui.SplitTunnelAppChoice
import ing.plexus.vpn.ui.VpnSettingsUiState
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
    private lateinit var settingsStore: VpnSettingsStore
    private var snapshot by mutableStateOf(ConnectionSnapshot())
    private var subscription by mutableStateOf<SubscriptionSnapshot?>(null)
    private var errorMessage by mutableStateOf<String?>(null)
    private var showSubscriptionInput by mutableStateOf(true)
    private var importingSubscription by mutableStateOf(false)
    private var refreshingSubscription by mutableStateOf(false)
    private var refreshError by mutableStateOf<SubscriptionError?>(null)
    private var settingsVisible by mutableStateOf(false)
    private var settingsPage by mutableStateOf(SettingsPage.Home)
    private var settingsState by mutableStateOf(VpnSettingsUiState())
    private var showVpnDisclosure by mutableStateOf(false)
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

    override fun attachBaseContext(newBase: Context) {
        val languageTag = VpnSettingsStore.languageTag(newBase)
        if (languageTag == null) {
            Locale.setDefault(newBase.resources.configuration.locales[0])
            super.attachBaseContext(newBase)
            return
        }
        val locale = Locale.forLanguageTag(languageTag)
        Locale.setDefault(locale)
        val configuration = Configuration(newBase.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsVisible = savedInstanceState?.getBoolean(StateSettingsVisible, false) ?: false
        settingsPage = savedInstanceState?.getString(StateSettingsPage)
            ?.let { runCatching { SettingsPage.valueOf(it) }.getOrNull() }
            ?: SettingsPage.Home
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        settingsStore = VpnSettingsStore(applicationContext)
        settingsState = settingsStore.load()
        applySystemBarAppearance(settingsState.themeMode)
        loadSplitTunnelApps()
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
                settingsState = settingsState.copy(
                    tunnelActive = serviceSnapshot.phase.isTunnelActive(),
                    hardLockdownEnabled = TunnelStateBus.hardLockdownEnabled,
                )
                when (serviceSnapshot.phase) {
                    ConnectionPhase.Connected -> errorMessage = null
                    ConnectionPhase.Error -> errorMessage = connectErrorText(serviceSnapshot.error)
                    else -> Unit
                }
            }
        }
        setContent {
            BackHandler(enabled = settingsVisible) {
                if (settingsPage == SettingsPage.Home) {
                    settingsVisible = false
                } else {
                    settingsPage = SettingsPage.Home
                }
            }
            val brandGlyph = painterResource(R.drawable.ic_tunnel_glyph)
            val connectGlyph = painterResource(R.drawable.ic_tunnel_glyph)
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
            val splitTunnelExclusionCount = settingsState.splitTunnelExclusions.size
            val splitTunnelSelectedSummary = resources.getQuantityString(
                R.plurals.split_tunnel_selected_summary,
                splitTunnelExclusionCount,
                splitTunnelExclusionCount,
            )
            val settingsStrings = SettingsScreenStrings(
                title = stringResource(R.string.settings),
                back = stringResource(R.string.back),
                appearanceTitle = stringResource(R.string.settings_appearance),
                themeTitle = stringResource(R.string.settings_theme),
                themeSystem = stringResource(R.string.theme_system),
                themeLight = stringResource(R.string.theme_light),
                themeDark = stringResource(R.string.theme_dark),
                languageTitle = stringResource(R.string.settings_language),
                languageSystem = stringResource(R.string.language_system),
                languageEnglish = stringResource(R.string.language_english),
                languageGerman = stringResource(R.string.language_german),
                languageRussian = stringResource(R.string.language_russian),
                vpnFeaturesTitle = stringResource(R.string.settings_vpn_features),
                splitTunnelTitle = stringResource(R.string.split_tunnel_title),
                enableSplitTunneling = stringResource(R.string.enable_split_tunneling),
                splitTunnelAppsTitle = stringResource(R.string.split_tunnel_apps_title),
                splitTunnelDescription = stringResource(R.string.split_tunnel_description),
                splitTunnelUnsupported = stringResource(R.string.split_tunnel_unsupported),
                splitTunnelSearchLabel = stringResource(R.string.split_tunnel_search),
                splitTunnelNoApps = stringResource(R.string.split_tunnel_no_apps),
                splitTunnelActiveTunnelNotice = stringResource(R.string.split_tunnel_active_notice),
                splitTunnelSelectedSummary = splitTunnelSelectedSummary,
                killSwitchTitle = stringResource(R.string.kill_switch_title),
                enableKillSwitch = stringResource(R.string.enable_kill_switch),
                killSwitchDescription = stringResource(R.string.kill_switch_description),
                killSwitchUnsupported = stringResource(R.string.kill_switch_unsupported),
                hardKillSwitchTitle = stringResource(R.string.hard_kill_switch_title),
                hardKillSwitchDescription = stringResource(R.string.hard_kill_switch_description),
                hardKillSwitchEnabled = stringResource(R.string.hard_kill_switch_enabled),
                hardKillSwitchDisabled = stringResource(R.string.hard_kill_switch_disabled),
                hardKillSwitchUnknown = stringResource(R.string.hard_kill_switch_unknown),
                openSystemVpnSettings = stringResource(R.string.open_system_vpn_settings),
                subscriptionTitle = stringResource(R.string.settings_subscription),
                changeSubscription = stringResource(R.string.manage_subscription),
                accountTitle = stringResource(R.string.settings_account),
                deleteAccountTitle = stringResource(R.string.delete_account),
                deleteAccountSummary = stringResource(R.string.delete_account_summary),
                enabled = stringResource(R.string.enabled),
                disabled = stringResource(R.string.disabled),
            )
            val activeFeatureText = listOfNotNull(
                if (settingsState.splitTunnelEnabled && settingsState.splitTunnelExclusions.isNotEmpty()) {
                    stringResource(R.string.split_tunnel_active_short)
                } else {
                    null
                },
                if (settingsState.killSwitchEnabled) stringResource(R.string.kill_switch_active_short) else null,
            ).joinToString(" · ").ifBlank { null }
            PlexusVpnTheme(themeMode = settingsState.themeMode) {
                if (settingsVisible) {
                    SettingsScreen(
                        strings = settingsStrings,
                        state = settingsState.copy(
                            tunnelActive = snapshot.phase.isTunnelActive(),
                            hardLockdownEnabled = TunnelStateBus.hardLockdownEnabled,
                        ),
                        capabilities = AndroidCapabilityMatrix.capabilities,
                        onBack = { settingsVisible = false },
                        onThemeModeChange = ::setThemeMode,
                        onLanguageChange = ::setLanguage,
                        onSplitTunnelEnabledChange = ::setSplitTunnelEnabled,
                        onSplitTunnelAppToggle = ::setSplitTunnelAppExcluded,
                        onKillSwitchEnabledChange = ::setKillSwitchEnabled,
                        onOpenSystemVpnSettings = ::openSystemVpnSettings,
                        onChangeSubscription = {
                            settingsVisible = false
                            errorMessage = null
                            showSubscriptionInput = true
                        },
                        onDeleteAccount = ::openAccountDeletion,
                        page = settingsPage,
                        onPageChange = { settingsPage = it },
                    )
                } else {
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
                        brandGlyph = brandGlyph,
                        connectGlyph = connectGlyph,
                        activeFeatureText = activeFeatureText,
                        onConnectClick = ::toggleTunnel,
                        onSelectEndpoint = ::selectEndpoint,
                        onImportSubscription = ::importSubscription,
                        onCancelSubscriptionInput = { showSubscriptionInput = false },
                        onChangeSubscription = {
                            errorMessage = null
                            showSubscriptionInput = true
                        },
                        onRefreshSubscription = ::refreshSubscription,
                        onSettingsClick = {
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = TunnelStateBus.hardLockdownEnabled,
                            )
                            settingsPage = SettingsPage.Home
                            settingsVisible = true
                        },
                    )
                }
                if (showVpnDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showVpnDisclosure = false },
                        title = { Text(stringResource(R.string.vpn_disclosure_title)) },
                        text = {
                            Column {
                                Text(stringResource(R.string.vpn_disclosure_body))
                                TextButton(onClick = ::openPrivacyPolicy) {
                                    Text(stringResource(R.string.privacy_policy))
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                acceptVpnDisclosure()
                                showVpnDisclosure = false
                                beginVpnConsent()
                            }) {
                                Text(stringResource(R.string.vpn_disclosure_continue))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showVpnDisclosure = false }) {
                                Text(stringResource(R.string.vpn_disclosure_not_now))
                            }
                        },
                    )
                }
            }
        }
        val installed = subscription
        if (installed != null && (installed.endpoints.isEmpty() || repository.refreshDue(installed))) {
            refreshSubscription()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(StateSettingsVisible, settingsVisible)
        outState.putString(StateSettingsPage, settingsPage.name)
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

    private fun loadSplitTunnelApps() {
        scope.launch {
            val apps = withContext(Dispatchers.IO) {
                val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                packageManager.queryIntentActivities(launchIntent, 0)
                    .mapNotNull { resolveInfo ->
                        val activityInfo = resolveInfo.activityInfo ?: return@mapNotNull null
                        val label = resolveInfo.loadLabel(packageManager).toString()
                            .takeIf { it.isNotBlank() }
                            ?: activityInfo.packageName
                        val icon = runCatching {
                            resolveInfo.loadIcon(packageManager).toBitmap(width = 96, height = 96).asImageBitmap()
                        }.getOrNull()
                        SplitTunnelAppChoice(
                            packageName = activityInfo.packageName,
                            label = label,
                            icon = icon,
                        )
                    }
                    .distinctBy { it.packageName }
                    .filter { it.packageName != packageName }
                    .sortedBy { it.label.lowercase(Locale.getDefault()) }
            }
            settingsState = settingsState.copy(splitTunnelApps = apps)
        }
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

    private fun setThemeMode(mode: PlexusThemeMode) {
        settingsStore.setThemeMode(mode)
        settingsState = settingsState.copy(themeMode = mode)
        applySystemBarAppearance(mode)
    }

    private fun applySystemBarAppearance(mode: PlexusThemeMode) {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val darkTheme = when (mode) {
            PlexusThemeMode.System -> systemDark
            PlexusThemeMode.Light -> false
            PlexusThemeMode.Dark -> true
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }

    private fun setLanguage(language: PlexusLanguage) {
        if (settingsState.language == language) return
        settingsStore.setLanguage(language)
        settingsState = settingsState.copy(language = language)
        recreate()
    }

    private fun setSplitTunnelEnabled(enabled: Boolean) {
        settingsStore.setSplitTunnelEnabled(enabled)
        settingsState = settingsState.copy(splitTunnelEnabled = enabled)
    }

    private fun setSplitTunnelAppExcluded(packageName: String, excluded: Boolean) {
        settingsStore.setSplitTunnelExcluded(packageName, excluded)
        settingsState = settingsState.copy(
            splitTunnelExclusions = if (excluded) {
                settingsState.splitTunnelExclusions + packageName
            } else {
                settingsState.splitTunnelExclusions - packageName
            },
        )
    }

    private fun setKillSwitchEnabled(enabled: Boolean) {
        settingsStore.setKillSwitchEnabled(enabled)
        settingsState = settingsState.copy(killSwitchEnabled = enabled)
    }

    private fun openAccountDeletion() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/delete-account")))
    }

    private fun openSystemVpnSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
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
                if (!vpnDisclosureAccepted()) {
                    showVpnDisclosure = true
                } else {
                    beginVpnConsent()
                }
            }
        }
    }

    private fun beginVpnConsent() {
        val consent = VpnService.prepare(this)
        if (consent == null) connectTunnel() else vpnConsent.launch(consent)
    }

    private fun vpnDisclosureAccepted(): Boolean =
        getSharedPreferences(PolicyPrefsName, MODE_PRIVATE).getBoolean(VpnDisclosureAcceptedKey, false)

    private fun acceptVpnDisclosure() {
        getSharedPreferences(PolicyPrefsName, MODE_PRIVATE)
            .edit()
            .putBoolean(VpnDisclosureAcceptedKey, true)
            .apply()
    }

    private fun openPrivacyPolicy() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PrivacyPolicyUrl)))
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

    private fun ConnectionPhase.isTunnelActive(): Boolean = when (this) {
        ConnectionPhase.Connecting,
        ConnectionPhase.Connected,
        ConnectionPhase.Degraded,
        ConnectionPhase.Reconnecting,
        -> true
        else -> false
    }

    companion object {
        private const val StateSettingsVisible = "settings_visible"
        private const val StateSettingsPage = "settings_page"
        private const val PolicyPrefsName = "policy-prefs"
        private const val VpnDisclosureAcceptedKey = "vpn-disclosure-accepted"
        private const val PrivacyPolicyUrl = "https://vpn.plexus.ing/datenschutz"
    }
}
