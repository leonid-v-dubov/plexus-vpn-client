package ing.plexus.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowInsetsControllerCompat
import ing.plexus.vpn.api.DualPathSubscriptionTransport
import ing.plexus.vpn.auth.AltchaSolver
import ing.plexus.vpn.auth.EncryptedAuthStore
import ing.plexus.vpn.auth.RegistrationScreen
import ing.plexus.vpn.auth.SignInScreen
import ing.plexus.vpn.auth.FeedbackImagePart
import ing.plexus.vpn.auth.VpnAuthClient
import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.api.SubscriptionApi
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.EndpointPingSample
import ing.plexus.vpn.core.control.EndToEndLatencyPolicy
import ing.plexus.vpn.core.control.PingWindowPolicy
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.core.control.EndpointHealthRecord
import ing.plexus.vpn.core.control.EndpointHealthRepository
import ing.plexus.vpn.core.control.ProgressStallDetector
import ing.plexus.vpn.core.control.SessionStatsCalculator
import ing.plexus.vpn.core.control.ThroughputEvidenceAttribution
import ing.plexus.vpn.core.control.ThroughputMeasurementAttribution
import ing.plexus.vpn.core.control.ThroughputSampleSource
import ing.plexus.vpn.core.control.TransportFailoverPolicy
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.core.subscription.LegacySubscriptionRepository
import ing.plexus.vpn.core.subscription.SubscriptionError
import ing.plexus.vpn.core.subscription.SubscriptionOperationResult
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.net.PhysicalNetwork
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.net.DataSubscriptionTelephony
import ing.plexus.vpn.net.EndpointPingProber
import ing.plexus.vpn.net.ProviderBaselineController
import ing.plexus.vpn.net.TunnelSpeedTester
import ing.plexus.vpn.platform.AndroidCapabilityMatrix
import ing.plexus.vpn.reliability.AlwaysOnHintPlanner
import ing.plexus.vpn.reliability.VpnReliabilityController
import ing.plexus.vpn.telemetry.AvailabilityPromptPolicy
import ing.plexus.vpn.telemetry.AvailabilityReporter
import ing.plexus.vpn.settings.VpnSettingsStore
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.vkturn.VkturnRuntime
import ing.plexus.vpn.storage.JsonlEndpointHealthStore
import ing.plexus.vpn.update.AppUpdateController
import ing.plexus.vpn.update.AppUpdateDownloadServiceLauncher
import ing.plexus.vpn.update.UpdateCheckSource
import ing.plexus.vpn.ui.AppUpdateStage
import ing.plexus.vpn.ui.AppUpdateStrings
import ing.plexus.vpn.ui.AppUpdateUiState
import ing.plexus.vpn.ui.PauseSliderField
import ing.plexus.vpn.ui.PauseSliderScale
import ing.plexus.vpn.ui.PauseValuePill
import ing.plexus.vpn.ui.PlexusAlertDialog
import ing.plexus.vpn.vkturnharvest.VkTurnHarvesterProviders
import ing.plexus.vpn.ui.ConnectScreenStrings
import ing.plexus.vpn.ui.EntrySplashOverlay
import ing.plexus.vpn.ui.CountryBypassPresets
import ing.plexus.vpn.ui.FeedbackScreenshotUiState
import ing.plexus.vpn.ui.FeedbackSendError
import ing.plexus.vpn.ui.FeedbackUiState
import ing.plexus.vpn.ui.MainConnectScreen
import ing.plexus.vpn.ui.PlexusLanguage
import ing.plexus.vpn.ui.PlexusThemeMode
import ing.plexus.vpn.ui.PlexusVpnTheme
import ing.plexus.vpn.ui.SettingsPage
import ing.plexus.vpn.ui.SettingsScreen
import ing.plexus.vpn.ui.SettingsScreenStrings
import ing.plexus.vpn.core.control.TrafficBucket
import ing.plexus.vpn.core.control.TrafficBuckets
import ing.plexus.vpn.storage.TrafficStatsStore
import ing.plexus.vpn.ui.SessionStatsUiState
import ing.plexus.vpn.ui.SplitTunnelAppChoice
import ing.plexus.vpn.ui.SpeedTestRowState
import ing.plexus.vpn.ui.SubscriptionMetaItem
import ing.plexus.vpn.ui.SubscriptionQuotaUiState
import ing.plexus.vpn.ui.SubscriptionSettingsUiState
import ing.plexus.vpn.ui.TrafficChartBar
import ing.plexus.vpn.ui.TrafficMiniUiState
import ing.plexus.vpn.ui.TrafficStatsScreen
import ing.plexus.vpn.ui.TrafficStatsStrings
import ing.plexus.vpn.ui.VpnSettingsUiState
import ing.plexus.vpn.ui.SplitTunnelPillState
import ing.plexus.vpn.vpn.NightSaverController
import ing.plexus.vpn.vpn.PendingTunnelStart
import ing.plexus.vpn.vpn.PlexusVpnService
import ing.plexus.vpn.vpn.TunnelErrorCodes
import ing.plexus.vpn.vpn.TunnelRuntime
import ing.plexus.vpn.vpn.TunnelSessionStatsBaseline
import ing.plexus.vpn.vpn.TunnelStateBus
import ing.plexus.vpn.vpn.XrayOutboundMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.IDN
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val stateMachine = ConnectionStateMachine()
    private lateinit var repository: LegacySubscriptionRepository
    private lateinit var authClient: VpnAuthClient
    private lateinit var settingsStore: VpnSettingsStore
    private lateinit var nightSaverController: NightSaverController
    private lateinit var healthStore: JsonlEndpointHealthStore
    private lateinit var healthRepository: EndpointHealthRepository
    private lateinit var networkIdentityProvider: AndroidNetworkIdentityProvider
    private lateinit var updateController: AppUpdateController
    private lateinit var diagnosticLog: DiagnosticLog
    private val appUpdatesEnabled = BuildConfig.FLAVOR == "full"
    private val dnsFilteringAvailable = BuildConfig.FLAVOR == "full"
    private var appUpdateState by mutableStateOf<AppUpdateUiState?>(null)
    private var currentAppUpdate: AppUpdateController.Update? = null
    private var appUpdateJob: kotlinx.coroutines.Job? = null
    private var appUpdatePollJob: kotlinx.coroutines.Job? = null
    private var subscriptionRefreshLoopJob: kotlinx.coroutines.Job? = null
    private var availabilityFlushJob: kotlinx.coroutines.Job? = null
    private var snapshot by mutableStateOf(ConnectionSnapshot())
    private var subscription by mutableStateOf<SubscriptionSnapshot?>(null)
    private var healthRecords by mutableStateOf<List<EndpointHealthRecord>>(emptyList())
    private var errorMessage by mutableStateOf<String?>(null)
    private var subscriptionEditorVisible by mutableStateOf(false)
    private var importingSubscription by mutableStateOf(false)
    private var subscriptionError by mutableStateOf<SubscriptionError?>(null)
    private var refreshingSubscription by mutableStateOf(false)
    private var authSignedIn by mutableStateOf(false)
    private var authBusy by mutableStateOf(false)
    private var signInRequested by mutableStateOf(false)
    private var signInProvisionsProfile = true
    private var provisioningSubscription by mutableStateOf(false)
    private var provisionSettingsError by mutableStateOf(false)
    private var authFailed by mutableStateOf(false)
    private var authSessionExpired by mutableStateOf(false)
    private var provisionFailed by mutableStateOf(false)
    private var authGoogleClientId by mutableStateOf<String?>(null)
    private var registrationRequested by mutableStateOf(false)
    private var registrationBusy by mutableStateOf(false)
    private var registrationFailed by mutableStateOf(false)
    private var registrationPolicyError by mutableStateOf(false)
    private var registrationSuccess by mutableStateOf(false)
    private var refreshError by mutableStateOf<SubscriptionError?>(null)
    // User-dismissed refresh failure: the popup stays hidden while the same
    // error persists, but reappears after a recovery-and-failure cycle.
    private var dismissedRefreshError by mutableStateOf<SubscriptionError?>(null)
    private var settingsVisible by mutableStateOf(false)
    private var trafficStatsVisible by mutableStateOf(false)
    private var trafficQuarterHours by mutableStateOf<List<TrafficBucket>>(emptyList())
    private var trafficDays by mutableStateOf<List<TrafficBucket>>(emptyList())
    private var trafficMonths by mutableStateOf<List<TrafficBucket>>(emptyList())
    private var trafficNowSec by mutableStateOf(System.currentTimeMillis() / 1000L)
    private val trafficStatsStore by lazy { TrafficStatsStore.getInstance(applicationContext) }
    private var entrySplashVisible by mutableStateOf(false)
    private var settingsPage by mutableStateOf(SettingsPage.Home)
    private var settingsRootPage by mutableStateOf(SettingsPage.Home)
    private var settingsState by mutableStateOf(VpnSettingsUiState())
    private var batteryOptimizationExempt by mutableStateOf<Boolean?>(null)
    private var alwaysOnHintVisible by mutableStateOf(false)
    private var feedbackState by mutableStateOf(FeedbackUiState())
    private var domainBypassSaveError by mutableStateOf(false)
    private var dnsFilterAllowlistSaving by mutableStateOf(false)
    private var dnsFilterAllowlistSaveError by mutableStateOf(false)
    private var splitTunnelSyncBusy by mutableStateOf(false)
    private var splitTunnelSyncError by mutableStateOf(false)
    private var splitTunnelDraft by mutableStateOf<SplitTunnelDraft?>(null)
    private var splitTunnelConflictState by mutableStateOf<VpnAuthClient.SplitTunnelAccountState?>(null)
    private var splitTunnelUploadJob: kotlinx.coroutines.Job? = null
    private var showVpnDisclosure by mutableStateOf(false)
    private var showAvailabilityPrompt by mutableStateOf(false)
    private var showPauseDialog by mutableStateOf(false)
    private var pausedUntilEpochMs by mutableLongStateOf(0L)
    private var experimentalRevealed by mutableStateOf(false)
    private var vkturnOptIn by mutableStateOf(false)
    private var showVkturnConsent by mutableStateOf(false)
    private var vkturnConsentChecked by mutableStateOf(false)
    private var vkturnConsentContextual by mutableStateOf(false)
    private var appUpdateDialogVisible by mutableStateOf(false)
    private var networkCountryIso by mutableStateOf<String?>(null)
    private var speedTestStates by mutableStateOf<Map<String, SpeedTestRowState>>(emptyMap())
    private var speedTestSizeBytes by mutableStateOf(DefaultSpeedTestBytes)
    private var endpointUsageVersion by mutableStateOf(0)
    private var pendingSpeedTestEndpointId: String? = null
    private var pendingSpeedTestObservedReconnect = false
    private var pendingSpeedTestRestore: SpeedTestRestore? = null
    private var pendingVpnConsentEphemeral = false
    private var activeSpeedTestRestore: SpeedTestRestore? = null
    private var speedTestJob: kotlinx.coroutines.Job? = null
    private var endpointPings by mutableStateOf<Map<String, Int>>(emptyMap())
    /** Per-entry sliding sample windows behind the displayed ping values —
     *  keyed by host:port group, fed by the probe loop and seeded from the
     *  journal. The display never reads raw cycle results: it reads the
     *  windowed minimum, so connecting the tunnel (and loading the radio)
     *  no longer makes every server's number jump for reasons unrelated to
     *  server quality. */
    private val endpointPingWindows = mutableMapOf<String, List<EndpointPingSample>>()
    private var endpointPingJob: kotlinx.coroutines.Job? = null
    private val endpointPingProber = EndpointPingProber()
    private var providerBaselineMbps by mutableStateOf<Double?>(null)
    private var providerBaselineNetworkKey: String? = null
    private var providerBaselineController: ProviderBaselineController? = null
    private var providerBaselineNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var diagnosticsExportInProgress = false
    private var bearerMigrationInProgress = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var verificationLatencyMs by mutableStateOf<Long?>(null)
    private var sessionStatsBaseline by mutableStateOf<TunnelSessionStatsBaseline?>(null)
    private var sessionStats by mutableStateOf<SessionStatsUiState?>(null)
    private var sessionProxyCounters by mutableStateOf<XrayOutboundMetrics.Counters?>(null)
    private var sessionProxyCountersBaseline: TunnelSessionStatsBaseline? = null
    private var sessionMetricsPollJob: kotlinx.coroutines.Job? = null
    private var activityResumed = false
    private val sessionStatsTickRunnable = object : Runnable {
        override fun run() {
            updateSessionStats()
            if (activityResumed && sessionStatsBaseline != null) {
                mainHandler.postDelayed(this, SessionStatsTickIntervalMs)
            }
        }
    }

    private val notificationPermissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // The result is not acted on: notifications degrade silently without
        // the permission, and the connect flow continues either way.
    }

    private val feedbackScreenshotPicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        addFeedbackScreenshots(uris.orEmpty())
    }

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            connectTunnel(markUserIntent = !pendingVpnConsentEphemeral)
            pendingVpnConsentEphemeral = false
        } else {
            stateMachine.failed(null, TunnelErrorCodes.VpnConsentDenied)
            snapshot = stateMachine.snapshot
            errorMessage = connectErrorText(TunnelErrorCodes.VpnConsentDenied)
        }
    }

    private val updateInstallPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (::updateController.isInitialized && updateController.canRequestPackageInstalls()) {
            installAppUpdate()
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
        entrySplashVisible = savedInstanceState == null
        settingsVisible = savedInstanceState?.getBoolean(StateSettingsVisible, false) ?: false
        trafficStatsVisible = savedInstanceState?.getBoolean(StateTrafficStatsVisible, false) ?: false
        settingsPage = savedInstanceState?.getString(StateSettingsPage)
            ?.let { runCatching { SettingsPage.valueOf(it) }.getOrNull() }
            ?: SettingsPage.Home
        settingsRootPage = savedInstanceState?.getString(StateSettingsRootPage)
            ?.let { runCatching { SettingsPage.valueOf(it) }.getOrNull() }
            ?: SettingsPage.Home
        subscriptionEditorVisible = savedInstanceState?.getBoolean(StateSubscriptionEditorVisible, false) ?: false
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        settingsStore = VpnSettingsStore(applicationContext)
        if (savedInstanceState == null) settingsStore.incrementAppLaunchCount()
        nightSaverController = NightSaverController(applicationContext, settingsStore)
        diagnosticLog = DiagnosticLog(applicationContext)
        healthStore = JsonlEndpointHealthStore(applicationContext)
        healthRepository = EndpointHealthRepository(
            healthStore,
            nowEpochSeconds = { System.currentTimeMillis() / 1000L },
        )
        networkIdentityProvider = AndroidNetworkIdentityProvider(applicationContext)
        providerBaselineController = ProviderBaselineController(
            scope = scope,
            currentNetworkKey = { networkIdentityProvider.currentNetworkKey() },
            networkAllowsBaseline = { networkIdentityProvider.currentNetworkAllowsProviderBaseline() },
            cachedBaselineMbps = { networkKey ->
                if (!networkIdentityProvider.currentPhysicalNetworkIsNonRoaming()) {
                    null
                } else {
                    settingsStore.providerBaselineMbps(networkKey, System.currentTimeMillis(), ProviderBaselineMaxAgeMs)
                }
            },
            saveBaselineMbps = { networkKey, mbps ->
                settingsStore.setProviderBaselineMbps(networkKey, mbps, System.currentTimeMillis())
            },
            measureMbps = {
                TunnelSpeedTester.measure(ProviderBaselineBytes, warmupBytes = ProviderBaselineWarmupBytes) { _, _ -> }.mbps
            },
            tunnelActive = { snapshot.phase.isTunnelActive() },
            onBaseline = { networkKey, mbps ->
                providerBaselineNetworkKey = networkKey
                providerBaselineMbps = mbps
            },
        )
        healthRecords = healthStore.load()
        settingsState = settingsStore.load().copy(
            diagnosticsVerboseEnabled = diagnosticLog.verboseEnabled,
            dnsFilteringAvailable = dnsFilteringAvailable,
        )
        applySystemBarAppearance(settingsState.themeMode)
        loadSplitTunnelApps()
        val store = EncryptedSubscriptionStore(applicationContext)
        migrateLegacyPlaintextSubscription(store)
        repository = LegacySubscriptionRepository(
            SubscriptionApi(
                DualPathSubscriptionTransport(
                    physicalNetwork = { PhysicalNetwork.resolve(applicationContext) },
                    tunnelConnected = {
                        snapshot.phase == ConnectionPhase.Connected || snapshot.phase == ConnectionPhase.Degraded
                    },
                ),
            ),
            store,
        ) { System.currentTimeMillis() / 1000L }
        subscription = repository.current()
        authClient = VpnAuthClient(EncryptedAuthStore(applicationContext))
        updateController = AppUpdateController(applicationContext)
        if (appUpdatesEnabled) initializeAppUpdates()
        authSignedIn = authClient.signedIn
        reconcileSplitTunnelSync()
        if (authSignedIn && subscription == null) {
            bootstrapProvisionedSubscription()
        } else if (!authSignedIn) {
            loadAuthProviders()
        }
        snapshot = TunnelStateBus.lastSnapshot ?: ConnectionSnapshot()
        pausedUntilEpochMs = settingsStore.vpnPauseUntil()
        experimentalRevealed = settingsStore.experimentalRevealed()
        vkturnOptIn = settingsStore.vkturnConsentValid(System.currentTimeMillis())
        VpnReliabilityController.evaluate(applicationContext, "activity-start")
        sessionStatsBaseline = TunnelStateBus.sessionStatsBaseline
        updateSessionStats()
        maybeScheduleProviderBaseline()
        TunnelStateBus.sessionStatsListener = { baseline ->
            mainHandler.post {
                sessionStatsBaseline = baseline
                updateSessionStats()
                syncSessionStatsTicker()
            }
        }
        TunnelStateBus.verificationLatencyListener = { latencyMs ->
            mainHandler.post {
                verificationLatencyMs = latencyMs
            }
        }
        verificationLatencyMs = TunnelStateBus.verificationLatencyMs
        TunnelStateBus.listener = { serviceSnapshot ->
            mainHandler.post {
                val phaseBeforeUpdate = snapshot.phase
                snapshot = serviceSnapshot
                pausedUntilEpochMs = settingsStore.vpnPauseUntil()
                if (serviceSnapshot.phase == ConnectionPhase.Error) maybeShowVkturnConsentPrompt()
                updateSessionStats()
                if (phaseBeforeUpdate != ConnectionPhase.Connected && serviceSnapshot.phase == ConnectionPhase.Connected) {
                    // The machine hosts are often unreachable without the tunnel
                    // on restricted networks; a fresh connect is exactly when the
                    // update path starts working, so it is the right moment to retry.
                    checkForAppUpdate()
                }
                if (serviceSnapshot.phase.isTunnelActive()) {
                    cancelProviderBaselineMeasurement()
                } else if (activityResumed) {
                    maybeScheduleProviderBaseline()
                }
                healthRecords = healthStore.load()
                val pendingId = pendingSpeedTestEndpointId
                if (pendingId != null && serviceSnapshot.phase != ConnectionPhase.Connected && serviceSnapshot.phase != ConnectionPhase.Error) {
                    pendingSpeedTestObservedReconnect = true
                }
                if (pendingId != null && serviceSnapshot.phase == ConnectionPhase.Connected) {
                    if (sameLogicalExit(serviceSnapshot.endpointId, pendingId)) {
                        val restore = pendingSpeedTestRestore
                        pendingSpeedTestEndpointId = null
                        pendingSpeedTestObservedReconnect = false
                        pendingSpeedTestRestore = null
                        runSpeedTest(pendingId, restore)
                    } else if (pendingSpeedTestObservedReconnect) {
                        val restore = pendingSpeedTestRestore
                        pendingSpeedTestEndpointId = null
                        pendingSpeedTestObservedReconnect = false
                        pendingSpeedTestRestore = null
                        speedTestStates = speedTestStates + (pendingId to SpeedTestRowState.Failed)
                        restoreTunnelAfterSpeedTest(restore)
                    }
                }
                if (serviceSnapshot.phase == ConnectionPhase.Error) {
                    pendingSpeedTestEndpointId?.let { failedId ->
                        val restore = pendingSpeedTestRestore
                        pendingSpeedTestEndpointId = null
                        pendingSpeedTestObservedReconnect = false
                        pendingSpeedTestRestore = null
                        speedTestStates = speedTestStates + (failedId to SpeedTestRowState.Failed)
                        // The measurement never started, but selecting its endpoint may
                        // already have torn down the tunnel the user had — put it back.
                        restoreTunnelAfterSpeedTest(restore)
                    }
                }
                settingsState = settingsState.copy(
                    tunnelActive = serviceSnapshot.phase.isTunnelActive(),
                    hardLockdownEnabled = currentHardLockdownState(),
                    alwaysOnEnabled = currentAlwaysOnState(),
                    batteryOptimizationExempt = batteryOptimizationExempt,
                )
                refreshAlwaysOnHint()
                when (serviceSnapshot.phase) {
                    ConnectionPhase.Connected -> {
                        errorMessage = null
                        // A working tunnel proves the network is back, so a
                        // leftover network-class refresh notice is stale noise.
                        // Account/content-class errors survive: a connect on
                        // cached endpoints says nothing about the account.
                        if (refreshError?.let { isNetworkClassRefreshError(it) } == true) {
                            refreshError = null
                            dismissedRefreshError = null
                        }
                    }
                    ConnectionPhase.Error -> {
                        errorMessage = connectErrorText(serviceSnapshot.error, serviceSnapshot.failureClass)
                        refreshSubscriptionAfterTunnelFailure()
                    }
                    else -> Unit
                }
            }
        }
        setContent {
            Box(modifier = Modifier.fillMaxSize()) {
            val settingsHomeScrollState = rememberSaveable(settingsVisible, saver = ScrollState.Saver) {
                ScrollState(0)
            }
            BackHandler(enabled = settingsVisible || trafficStatsVisible) {
                if (trafficStatsVisible) {
                    // Traffic stats float above whatever opened them: settings
                    // stay mounted underneath, so closing lands back in the
                    // settings tree for settings-originated opens and on the
                    // main screen for main-originated ones.
                    trafficStatsVisible = false
                } else if (settingsPage == settingsRootPage) {
                    settingsVisible = false
                } else {
                    settingsPage = settingsRootPage
                    subscriptionEditorVisible = false
                }
            }
            LaunchedEffect(Unit) {
                while (true) {
                    refreshTrafficStats()
                    delay(30_000L)
                }
            }
            // Staged contour edits apply on every exit path (back, page
            // switch, settings close): routing never lags what the user saw.
            LaunchedEffect(settingsVisible, settingsPage) {
                if (!settingsVisible || settingsPage != SettingsPage.SplitTunneling) {
                    applySplitTunnelDraft()
                }
            }
            LaunchedEffect(entrySplashVisible) {
                if (!entrySplashVisible) maybeShowAvailabilityPrompt()
            }
            val connectGlyph = painterResource(R.drawable.ic_connect_tunnel)
            val splashArtwork = painterResource(R.drawable.ic_splash_artwork)
            val cityHelsinki = stringResource(R.string.endpoint_helsinki)
            val cityFrankfurt = stringResource(R.string.endpoint_frankfurt)
            val cityNuremberg = stringResource(R.string.endpoint_nuremberg)
            val cityMoscow = stringResource(R.string.endpoint_moscow)
            val countryFinland = stringResource(R.string.endpoint_finland)
            val countryGermany = stringResource(R.string.endpoint_germany)
            val countryRussia = stringResource(R.string.endpoint_russia)
            val fallbackProfileTitle = stringResource(R.string.subscription_ready)
            // The refresh notice is a complete short sentence per error class,
            // never a template+reason composition — the composition duplicated
            // itself ("refresh failed: failed to reach...") and wrapped badly.
            val refreshNoticeText = refreshError?.takeIf { it != dismissedRefreshError }?.let { stringResource(refreshNoticeResource(it)) }
            val currentSubscription = subscription
            val networkKey = networkIdentityProvider.currentNetworkKey()
            val healthByEndpoint = healthRecords
                .filter { it.networkKey == networkKey }
                .associateBy { it.endpointId }
            val activeSnapshotEndpointId = snapshot.endpointId.takeIf { snapshot.phase.isTunnelActive() }
            val selectionPlan = currentSubscription?.let {
                TransportFailoverPolicy.plan(
                    endpoints = it.endpoints,
                    preferredEndpointId = it.selectedEndpointId,
                    currentEndpointId = activeSnapshotEndpointId,
                )
            }
            val visibleEndpoints = currentSubscription?.let {
                TransportFailoverPolicy.visibleEndpoints(
                    endpoints = it.endpoints,
                    activeEndpointId = activeSnapshotEndpointId,
                )
            }.orEmpty()
            fun localizeEndpointTitle(endpoint: Endpoint): Endpoint = when (endpoint.title.lowercase()) {
                "finland" -> endpoint.copy(title = countryFinland)
                "germany" -> endpoint.copy(title = countryGermany)
                "russia" -> endpoint.copy(title = countryRussia)
                "helsinki" -> endpoint.copy(title = cityHelsinki)
                "frankfurt" -> endpoint.copy(title = cityFrankfurt)
                "nuremberg" -> endpoint.copy(title = cityNuremberg)
                "moscow" -> endpoint.copy(title = cityMoscow)
                else -> endpoint
            }
            val displayEndpoints = visibleEndpoints.map { endpoint ->
                val localized = localizeEndpointTitle(endpoint)
                val health = healthByEndpoint[endpoint.id]
                val entryPing = endpointPings[endpoint.id]
                val laneLeg = endpoint.laneLatencyMs
                localized.copy(
                    health = health?.displayHealth(10) ?: localized.health,
                    // Relay rows carry the server path-quality probe of the
                    // relay→exit lane in laneLatencyMs — a full HTTPS round trip
                    // through the uplink, not a network RTT. The entry handshake
                    // ping alone is the RTT to the Moscow relay, so their sum is
                    // the honest path-quality figure for comparing exits; it is
                    // an estimate for ordering, not a measured RTT. Direct
                    // routes keep the plain ping.
                    latencyMs = when {
                        entryPing != null && laneLeg != null -> entryPing + laneLeg
                        else -> entryPing
                    },
                )
            }
            val activeVisibleEndpointId = activeSnapshotEndpointId
                ?.takeIf { activeId -> visibleEndpoints.any { it.id == activeId } }
            val automaticFastestEuSelected = currentSubscription?.selectedEndpointId ==
                TransportFailoverPolicy.AutomaticFastestEuEndpointId
            val automaticFastestEuTarget = currentSubscription?.let {
                TransportFailoverPolicy.fastestEuropeanExit(
                    endpoints = healthMergedEndpoints(it.endpoints),
                    activeEndpointId = activeSnapshotEndpointId,
                    latencyByEndpointId = endpointPings,
                endToEndLatencyByEndpointId = endToEndLatencies(),
                )
            }
            val uiSelectedEndpointId = activeVisibleEndpointId
                ?: if (automaticFastestEuSelected) {
                    automaticFastestEuTarget?.id ?: selectionPlan?.preferredEndpointId
                } else {
                    selectionPlan?.preferredEndpointId
                }
            val quickSwitchEndpoints = endpointUsageVersion.let {
                val counts = settingsStore.endpointUsageCounts()
                val candidates = displayEndpoints.filter {
                    it.protocol != TransportProtocol.Unsupported && it.id != uiSelectedEndpointId
                }
                val byUsage = candidates
                    .filter { (counts[it.id] ?: 0) > 0 }
                    .sortedByDescending { counts[it.id] ?: 0 }
                val latencyFill = candidates
                    .filter { candidate -> byUsage.none { it.id == candidate.id } }
                    .sortedBy { it.latencyMs ?: Int.MAX_VALUE }
                (byUsage + latencyFill).distinctBy { it.id }
            }
            val platformLocale = LocalLocale.current.platformLocale
            val usedBytes = currentSubscription?.quota?.usedBytes
            val totalBytes = currentSubscription?.quota?.totalBytes
            val monthlyQuotaText = when {
                usedBytes != null && totalBytes != null ->
                    formatBytes(usedBytes) + "/" + formatBytes(totalBytes)
                usedBytes != null -> formatBytes(usedBytes) + "/∞"
                else -> null
            }
            val dailyUsedBytes = currentSubscription?.quota?.dailyUsedBytes
            val dailyTotalBytes = currentSubscription?.quota?.dailyTotalBytes
            val quotaText = if (dailyUsedBytes != null && dailyTotalBytes != null) {
                val dailyText = formatBytes(dailyUsedBytes) + "/" + formatBytes(dailyTotalBytes)
                listOfNotNull(monthlyQuotaText, dailyText).joinToString(" · ")
            } else {
                monthlyQuotaText
            }
            val monthlyFraction = if (usedBytes != null && totalBytes != null && totalBytes > 0L) {
                (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
            val dailyFraction = if (dailyUsedBytes != null && dailyTotalBytes != null && dailyTotalBytes > 0L) {
                (dailyUsedBytes.toDouble() / dailyTotalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
            val quotaProgress = if (usedBytes != null) {
                listOfNotNull(monthlyFraction, dailyFraction).maxOrNull() ?: 0f
            } else {
                null
            }
            val quotaExpiresText = currentSubscription?.quota?.expiresAtEpochSeconds?.let { expiresAt ->
                stringResource(R.string.quota_valid_until, formatDateEpochSeconds(expiresAt))
            }
            val strings = ConnectScreenStrings(
                appName = stringResource(R.string.app_name),
                settings = stringResource(R.string.settings),
                close = stringResource(R.string.close),
                connect = stringResource(R.string.connect),
                connecting = stringResource(R.string.connecting),
                connectingTo = stringResource(R.string.connecting_to),
                connected = stringResource(R.string.connected),
                degraded = stringResource(R.string.degraded),
                stop = stringResource(R.string.stop),
                pause = stringResource(R.string.pause),
                paused = stringResource(R.string.paused),
                resume = stringResource(R.string.resume),
                disconnected = stringResource(R.string.disconnected),
                connectionFailed = stringResource(R.string.connection_failed),
                endpointSummary = stringResource(R.string.endpoint_summary),
                endpointSummaryXhttp = stringResource(R.string.endpoint_summary_xhttp),
                endpointUnsupported = stringResource(R.string.endpoint_unsupported),
                healthUnknown = stringResource(R.string.health_unknown),
                healthGood = stringResource(R.string.health_good),
                healthDegraded = stringResource(R.string.health_degraded),
                healthDown = stringResource(R.string.health_down),
                latencyUnknown = stringResource(R.string.latency_unknown),
                quotaUnavailable = stringResource(R.string.quota_unavailable),
                sessionUptimeLabel = stringResource(R.string.session_uptime_label),
                sessionDownloadLabel = stringResource(R.string.session_download_label),
                sessionUploadLabel = stringResource(R.string.session_upload_label),
                endpointsTitle = stringResource(R.string.endpoints_title),
                endpointFastestEu = stringResource(R.string.endpoint_fastest_eu),
                endpointsFrequentlyUsed = stringResource(R.string.endpoints_frequently_used),
                noEndpointsYet = stringResource(R.string.no_endpoints_yet),
                importSubscription = stringResource(R.string.import_subscription),
                subscriptionReady = stringResource(R.string.subscription_ready),
                refresh = stringResource(R.string.refresh),
                refreshing = stringResource(R.string.refreshing),
                noSubscription = stringResource(R.string.no_subscription),
                measureSpeed = stringResource(R.string.measure_speed),
                speedTestTitle = stringResource(R.string.speed_test_title),
                speedTestBodyActive = stringResource(R.string.speed_test_body_active),
                speedTestBodyConnect = stringResource(R.string.speed_test_body_connect),
                speedTestStart = stringResource(R.string.speed_test_start),
                speedTestSizeLabel = stringResource(R.string.speed_test_size_label),
                speedTestSizeLess = stringResource(R.string.speed_test_size_less),
                speedTestSizeAccurate = stringResource(R.string.speed_test_size_accurate),
                speedTestProviderLabel = stringResource(R.string.speed_test_provider_label),
                speedTestFailedLabel = stringResource(R.string.speed_test_failed),
                reliabilityTitle = stringResource(R.string.reliability_title),
                reliabilityBannerLimited = stringResource(R.string.reliability_banner_limited),
                alwaysOnHintTitle = stringResource(R.string.alwayson_hint_title),
                alwaysOnHintBody = stringResource(R.string.alwayson_hint_body),
                alwaysOnHintAction = stringResource(R.string.alwayson_hint_action),
                alwaysOnHintDismiss = stringResource(R.string.alwayson_hint_dismiss),
            )
            val appUpdateStrings = AppUpdateStrings(
                availableTitle = stringResource(R.string.update_available_title),
                availableBody = stringResource(R.string.update_available_body),
                download = stringResource(R.string.update_download),
                downloadingTitle = stringResource(R.string.update_downloading),
                verifyingTitle = stringResource(R.string.update_verifying),
                readyTitle = stringResource(R.string.update_ready_title),
                readyBody = stringResource(R.string.update_ready_body),
                install = stringResource(R.string.update_install),
                failedTitle = stringResource(R.string.update_failed_title),
                failedBody = stringResource(R.string.update_failed_body),
                retry = stringResource(R.string.update_retry),
                cancel = stringResource(R.string.cancel),
                permissionTitle = stringResource(R.string.update_permission_title),
                permissionBody = stringResource(R.string.update_permission_body),
                openSettings = stringResource(R.string.update_permission_action),
            )
            // Count only what is actually excluded on this device: catalog entries
            // for apps the user never installed stay in the set deliberately (a
            // later install is covered automatically), but they must not inflate
            // the summary — ten phantom rows read as a bug next to one real app.
            val installedPackageNames = settingsState.splitTunnelApps.map { it.packageName }.toSet()
            val splitTunnelExcludedCount = settingsState.splitTunnelExclusions.count { it in installedPackageNames }
            val splitTunnelIncludedCount = settingsState.splitTunnelInclusions.count { it in installedPackageNames }
            val splitTunnelSelectedSummary = resources.getQuantityString(
                R.plurals.split_tunnel_selected_summary,
                splitTunnelExcludedCount,
                splitTunnelExcludedCount,
            )
            val splitTunnelIncludedSummary = resources.getQuantityString(
                R.plurals.split_tunnel_included_summary,
                splitTunnelIncludedCount,
                splitTunnelIncludedCount,
            )
            val detectedNetworkCountry = networkCountryIso
            val countryPresetAvailableNow = CountryBypassPresets.catalogFor(detectedNetworkCountry) != null
            val detectedCountryName = detectedNetworkCountry?.let {
                java.util.Locale.Builder().setRegion(it.uppercase()).build().getDisplayCountry(java.util.Locale.getDefault())
            } ?: stringResource(R.string.country_preset_country_unknown)
            val countryPresetFlagEmoji = detectedNetworkCountry?.takeIf { it.length == 2 }?.uppercase()?.let { iso ->
                buildString {
                    iso.forEach { ch -> append(String(Character.toChars(0x1F1E6 + (ch - 'A')))) }
                }
            }
            val countryPresetStatusLine = if (countryPresetAvailableNow) {
                stringResource(R.string.country_preset_current, detectedCountryName)
            } else {
                stringResource(R.string.country_preset_unsupported, detectedCountryName)
            }
            val splitDraftNow = splitTunnelDraft
            val excludeAtomsRaw = when {
                splitDraftNow?.excludeDomainAtoms != null -> splitDraftNow.excludeDomainAtoms
                else -> effectiveSplitTunnelDomains(SplitTunnelMode.Exclude)
            }
            val domainBypassAtomsDisplay = excludeAtomsRaw.orEmpty().map(::displayableBypassAtom)
            val includeDomainAtomsDisplay = (
                splitDraftNow?.includeDomainAtoms ?: settingsState.splitTunnelIncludeDomainAtoms
                ).orEmpty().map(::displayableBypassAtom)
            val nightSaverHomeSummary = stringResource(
                R.string.night_saver_home_summary,
                formatClockMinute(settingsState.nightSaverStartMinute),
                formatClockMinute(settingsState.nightSaverEndMinute),
            )
            val settingsStrings = SettingsScreenStrings(
                title = stringResource(R.string.settings),
                back = stringResource(R.string.back),
                appearanceTitle = stringResource(R.string.settings_appearance),
                appearanceCaption = stringResource(R.string.appearance_caption),
                vpnFeaturesCaption = stringResource(R.string.vpn_features_caption),
                subscriptionCaption = stringResource(R.string.subscription_caption),
                accountCaption = stringResource(R.string.account_caption),
                subscriptionActivePill = stringResource(R.string.subscription_active_pill),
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
                splitTunnelOnlySelected = stringResource(R.string.split_tunnel_only_selected),
                splitTunnelActiveTunnelNotice = stringResource(R.string.split_tunnel_active_notice),
                splitTunnelSelectedSummary = splitTunnelSelectedSummary,
                splitTunnelIncludedSummary = splitTunnelIncludedSummary,
                splitTunnelModeTitle = stringResource(R.string.split_tunnel_mode_title),
                splitTunnelModeExclude = stringResource(R.string.split_tunnel_mode_exclude),
                splitTunnelModeInclude = stringResource(R.string.split_tunnel_mode_include),
                splitTunnelModeExcludeDescription = stringResource(R.string.split_tunnel_mode_exclude_description),
                splitTunnelModeIncludeDescription = stringResource(R.string.split_tunnel_mode_include_description),
                splitTunnelIncludePrepTitle = stringResource(R.string.split_tunnel_include_prep_title),
                splitTunnelIncludePrepBody = stringResource(R.string.split_tunnel_include_prep_body),
                splitTunnelIncludePrepDomains = stringResource(R.string.split_tunnel_include_prep_domains),
                splitTunnelIncludePrepApps = stringResource(R.string.split_tunnel_include_prep_apps),
                splitTunnelIncludeRulesTitle = stringResource(R.string.split_tunnel_include_rules_title),
                splitTunnelIncludeRulesEmpty = stringResource(R.string.split_tunnel_include_rules_empty),
                splitTunnelSyncTitle = stringResource(R.string.split_tunnel_sync_title),
                splitTunnelSyncDescription = stringResource(R.string.split_tunnel_sync_description),
                splitTunnelSyncError = stringResource(R.string.split_tunnel_sync_error),
                splitTunnelSyncOn = stringResource(R.string.split_tunnel_sync_on),
                splitTunnelSyncOff = stringResource(R.string.split_tunnel_sync_off),
                splitTunnelTabApps = stringResource(R.string.split_tunnel_tab_apps),
                splitTunnelTabDomains = stringResource(R.string.split_tunnel_tab_domains),
                splitTunnelAppsContourTitle = stringResource(R.string.split_tunnel_apps_contour_title),
                splitTunnelAppsContourSubtitle = stringResource(R.string.split_tunnel_apps_contour_subtitle),
                splitTunnelDomainsContourTitle = stringResource(R.string.split_tunnel_domains_contour_title),
                splitTunnelDomainsContourSubtitle = stringResource(R.string.split_tunnel_domains_contour_subtitle),
                splitTunnelModeAppsExcludeDescription = stringResource(R.string.split_tunnel_mode_apps_exclude_description),
                splitTunnelModeAppsIncludeDescription = stringResource(R.string.split_tunnel_mode_apps_include_description),
                splitTunnelModeDomainsExcludeDescription = stringResource(R.string.split_tunnel_mode_domains_exclude_description),
                splitTunnelModeDomainsIncludeDescription = stringResource(R.string.split_tunnel_mode_domains_include_description),
                splitTunnelAppsBypassCount = stringResource(R.string.split_tunnel_apps_bypass_count),
                splitTunnelAppsThroughCount = stringResource(R.string.split_tunnel_apps_through_count),
                splitTunnelDomainsBypassCount = stringResource(R.string.split_tunnel_domains_bypass_count),
                splitTunnelDomainsThroughCount = stringResource(R.string.split_tunnel_domains_through_count),
                splitTunnelAddDomainHint = stringResource(R.string.split_tunnel_add_domain_hint),
                splitTunnelAddDomainButton = stringResource(R.string.split_tunnel_add_domain_button),
                splitTunnelDomainsEmpty = stringResource(R.string.split_tunnel_domains_empty),
                splitTunnelBulkEdit = stringResource(R.string.split_tunnel_bulk_edit),
                splitTunnelSystemRules = stringResource(R.string.split_tunnel_system_rules),
                splitTunnelSystemRulesBody = stringResource(R.string.split_tunnel_system_rules_body),
                splitTunnelApplyBanner = stringResource(R.string.split_tunnel_apply_banner),
                splitTunnelApplyAction = stringResource(R.string.split_tunnel_apply_action),
                countryPresetTitle = stringResource(R.string.country_preset_title),
                countryPresetCurrent = countryPresetStatusLine,
                countryPresetDescription = stringResource(R.string.country_preset_description),
                countryPresetDomainsDescription = stringResource(R.string.country_preset_domains_description),
                countryPresetAppsBoxTitle = stringResource(R.string.country_preset_apps_box_title, detectedCountryName),
                countryPresetAppsBoxSub = stringResource(R.string.country_preset_apps_box_sub),
                countryPresetDomainsBoxTitle = stringResource(
                    R.string.country_preset_domains_box_title,
                    detectedNetworkCountry.orEmpty(),
                ),
                countryPresetDomainsBoxSub = stringResource(R.string.country_preset_domains_box_sub),
                countryPresetBoxUnsupportedSub = stringResource(R.string.country_preset_box_unsupported_sub),
                countryPresetPrivacyNote = stringResource(R.string.country_preset_privacy_note),
                countryPresetViewRules = stringResource(R.string.country_preset_view_rules),
                countryPresetRulesTitle = stringResource(R.string.country_preset_rules_title),
                countryPresetRulesSyntax = stringResource(R.string.country_preset_rules_syntax),
                countryPresetRulesEmpty = stringResource(R.string.country_preset_rules_empty),
                countryPresetEditSignIn = stringResource(R.string.country_preset_edit_sign_in),
                countryPresetSaveError = stringResource(R.string.country_preset_save_error),
                countryPresetOverwriteTitle = stringResource(R.string.country_preset_overwrite_title),
                countryPresetOverwriteText = stringResource(R.string.country_preset_overwrite_text),
                countryPresetOverwriteConfirm = stringResource(R.string.country_preset_overwrite_confirm),
                dnsFilterTitle = stringResource(R.string.dns_filter_title),
                enableDnsFiltering = stringResource(R.string.enable_dns_filtering),
                dnsFilterDescription = stringResource(R.string.dns_filter_description),
                dnsFilterActiveTunnelNotice = stringResource(R.string.dns_filter_active_notice),
                dnsFilterCategoriesTitle = stringResource(R.string.dns_filter_categories_title),
                dnsFilterAdsTitle = stringResource(R.string.dns_filter_ads_title),
                dnsFilterAdsDescription = stringResource(R.string.dns_filter_ads_description),
                dnsFilterThreatsTitle = stringResource(R.string.dns_filter_threats_title),
                dnsFilterThreatsDescription = stringResource(R.string.dns_filter_threats_description),
                dnsFilterAllowlistTitle = stringResource(R.string.dns_filter_allowlist_title),
                dnsFilterAllowlistSyntax = stringResource(R.string.dns_filter_allowlist_syntax),
                dnsFilterAllowlistEmpty = stringResource(R.string.dns_filter_allowlist_empty),
                dnsFilterAllowlistSaveError = stringResource(R.string.dns_filter_allowlist_save_error),
                dnsFilterLimitsTitle = stringResource(R.string.dns_filter_limits_title),
                dnsFilterLimitsDescription = stringResource(R.string.dns_filter_limits_description),
                dnsFilterSourcesTitle = stringResource(R.string.dns_filter_sources_title),
                dnsFilterSourcesDescription = stringResource(R.string.dns_filter_sources_description),
                killSwitchTitle = stringResource(R.string.kill_switch_title),
                enableKillSwitch = stringResource(R.string.enable_kill_switch),
                killSwitchDescription = stringResource(R.string.kill_switch_description),
                killSwitchUnsupported = stringResource(R.string.kill_switch_unsupported),
                hardKillSwitchTitle = stringResource(R.string.hard_kill_switch_title),
                hardKillSwitchDescription = stringResource(R.string.hard_kill_switch_description),
                hardKillSwitchEnabled = stringResource(R.string.hard_kill_switch_enabled),
                hardKillSwitchDisabled = stringResource(R.string.hard_kill_switch_disabled),
                hardKillSwitchUnknown = stringResource(R.string.hard_kill_switch_unknown),
                hardKillSwitchWarning = stringResource(R.string.hard_kill_switch_warning),
                hardKillSwitchSplitNote = stringResource(R.string.hard_kill_switch_split_note),
                killSwitchHomeHardOn = stringResource(R.string.kill_switch_home_hard_on),
                killSwitchHomeSoftOnly = stringResource(R.string.kill_switch_home_soft_only),
                openSystemVpnSettings = stringResource(R.string.open_system_vpn_settings),
                reliabilityTitle = stringResource(R.string.reliability_title),
                reliabilityBatteryUnrestricted = stringResource(R.string.reliability_battery_unrestricted),
                reliabilityBatteryRestricted = stringResource(R.string.reliability_battery_restricted),
                reliabilityBatteryUnknown = stringResource(R.string.reliability_battery_unknown),
                batteryOptimizationSectionTitle = stringResource(R.string.battery_optimization_section_title),
                batteryOptimizationDescription = stringResource(R.string.battery_optimization_description),
                batteryOptimizationStateExempted = stringResource(R.string.battery_optimization_state_exempted),
                batteryOptimizationStateRestricted = stringResource(R.string.battery_optimization_state_restricted),
                batteryOptimizationAction = stringResource(R.string.battery_optimization_action),
                reliabilityAlwaysOnTitle = stringResource(R.string.reliability_always_on_title),
                reliabilityAlwaysOnDescription = stringResource(R.string.reliability_always_on_description),
                reliabilityAlwaysOnSteps = stringResource(R.string.reliability_always_on_steps),
                reliabilityAlwaysOnStateProtected = stringResource(R.string.reliability_always_on_state_protected),
                reliabilityAlwaysOnStateRestart = stringResource(R.string.reliability_always_on_state_restart),
                reliabilityAlwaysOnStateOff = stringResource(R.string.reliability_always_on_state_off),
                reliabilityAlwaysOnStateUnknown = stringResource(R.string.reliability_always_on_state_unknown),
                nightSaverTitle = stringResource(R.string.night_saver_title),
                nightSaverHomeSummary = nightSaverHomeSummary,
                enableNightSaver = stringResource(R.string.enable_night_saver),
                nightSaverDescription = stringResource(R.string.night_saver_description),
                nightSaverScheduleTitle = stringResource(R.string.night_saver_schedule_title),
                nightSaverStartLabel = stringResource(R.string.night_saver_start_label),
                nightSaverEndLabel = stringResource(R.string.night_saver_end_label),
                nightSaverTimeDialogTitle = stringResource(R.string.night_saver_time_dialog_title),
                nightSaverHourLabel = stringResource(R.string.night_saver_hour_label),
                nightSaverMinuteLabel = stringResource(R.string.night_saver_minute_label),
                nightSaverCollapsedWarning = stringResource(R.string.night_saver_collapsed_warning),
                nightSaverTrafficLimitTitle = stringResource(R.string.night_saver_traffic_limit_title),
                nightSaverTrafficLimitDescription = stringResource(R.string.night_saver_traffic_limit_description),
                nightSaverAppsTitle = stringResource(R.string.night_saver_apps_title),
                nightSaverAppsDescription = stringResource(R.string.night_saver_apps_description),
                nightSaverSystemNote = stringResource(R.string.night_saver_system_note),
                save = stringResource(R.string.save),
                subscriptionTitle = stringResource(R.string.settings_subscription),
                changeSubscription = stringResource(R.string.manage_subscription),
                addSubscription = stringResource(R.string.import_subscription),
                saveSubscription = stringResource(R.string.save_subscription),
                deleteSubscription = stringResource(R.string.delete_subscription),
                deleteSubscriptionConfirmTitle = stringResource(R.string.delete_subscription_confirm_title),
                deleteSubscriptionConfirmBody = stringResource(R.string.delete_subscription_confirm_body),
                subscriptionInputTitle = stringResource(R.string.subscription_input_title),
                subscriptionUrlLabel = stringResource(R.string.subscription_url_label),
                paste = stringResource(R.string.paste),
                copySubscriptionUrl = stringResource(R.string.subscription_copy_url),
                importing = stringResource(R.string.importing),
                getConfiguration = stringResource(R.string.get_configuration),
                getNewConfiguration = stringResource(R.string.get_new_configuration),
                provisioningInProgress = stringResource(R.string.provisioning_progress),
                provisionReplaceTitle = stringResource(R.string.provision_replace_title),
                provisionReplaceBody = stringResource(R.string.provision_replace_body),
                cancel = stringResource(R.string.cancel),
                noSubscription = stringResource(R.string.no_subscription),
                accountTitle = stringResource(R.string.settings_account),
                deleteAccountTitle = stringResource(R.string.delete_account),
                deleteAccountSummary = stringResource(R.string.delete_account_summary),
                experimentalTitle = stringResource(R.string.experimental_title),
                experimentalCaption = stringResource(R.string.experimental_caption),
                vkturnTitle = stringResource(R.string.vkturn_transport_title),
                vkturnSummary = stringResource(R.string.vkturn_transport_summary),
                signOutTitle = stringResource(R.string.sign_out),
                signOutSummary = stringResource(R.string.sign_out_summary),
                diagnosticsTitle = stringResource(R.string.settings_diagnostics),
                diagnosticsCaption = stringResource(R.string.diagnostics_caption),
                diagnosticsHomeSummary = stringResource(R.string.diagnostics_home_summary),
                diagnosticsLogTitle = stringResource(R.string.diagnostics_log_title),
                diagnosticsVerboseTitle = stringResource(R.string.diagnostics_verbose_title),
                diagnosticsVerboseDescription = stringResource(R.string.diagnostics_verbose_description),
                connectionRouteTitle = stringResource(R.string.connection_route_title),
                connectionRouteDescription = stringResource(R.string.connection_route_description),
                availabilityReportingTitle = stringResource(R.string.availability_reporting_title),
                availabilityReportingDescription = stringResource(R.string.availability_reporting_description),
                diagnosticsPrivacyDescription = stringResource(R.string.diagnostics_privacy_description),
                diagnosticsExportTitle = stringResource(R.string.diagnostics_export_title),
                diagnosticsExportDescription = stringResource(R.string.diagnostics_export_description),
                diagnosticsExportAction = stringResource(R.string.diagnostics_export_action),
                supportTitle = stringResource(R.string.settings_support),
                supportDiagnosticsTitle = stringResource(R.string.settings_support_diagnostics),
                signOutConfirmTitle = stringResource(R.string.sign_out_confirm_title),
                signOutConfirmBody = stringResource(R.string.sign_out_confirm_body),
                feedbackCaption = stringResource(R.string.feedback_caption),
                trafficStatsRowTitle = stringResource(R.string.traffic_settings_row),
                trafficStatsRowSummary = stringResource(R.string.traffic_settings_caption),
                feedbackTitle = stringResource(R.string.feedback_title),
                feedbackHomeSummary = stringResource(R.string.feedback_home_summary),
                feedbackInputLabel = stringResource(R.string.feedback_input_label),
                feedbackInputPlaceholder = stringResource(R.string.feedback_input_placeholder),
                feedbackAttachDiagnostics = stringResource(R.string.feedback_attach_diagnostics),
                feedbackAttachDiagnosticsDescription = stringResource(R.string.feedback_attach_diagnostics_description),
                feedbackScreenshotsTitle = stringResource(R.string.feedback_screenshots_title),
                feedbackScreenshotsDescription = stringResource(R.string.feedback_screenshots_description),
                feedbackAddScreenshots = stringResource(R.string.feedback_add_screenshots),
                feedbackRemoveScreenshot = stringResource(R.string.feedback_remove_screenshot),
                feedbackSend = stringResource(R.string.feedback_send),
                feedbackSending = stringResource(R.string.feedback_sending),
                feedbackSentTitle = stringResource(R.string.feedback_sent_title),
                feedbackSentBody = stringResource(R.string.feedback_sent_body),
                feedbackErrorNetwork = stringResource(R.string.feedback_error_network),
                feedbackErrorRateLimited = stringResource(R.string.feedback_error_rate_limited),
                feedbackSignInRequired = stringResource(R.string.feedback_sign_in_required),
                feedbackSignInAction = stringResource(R.string.sign_in_action),
                enabled = stringResource(R.string.enabled),
                disabled = stringResource(R.string.disabled),
            )
            val subscriptionTitleText = currentSubscription?.profileTitle
                ?: currentSubscription?.let { fallbackProfileTitle }
            val subscriptionSettingsState = SubscriptionSettingsUiState(
                installed = currentSubscription != null,
                title = subscriptionTitleText,
                summary = if (currentSubscription == null) {
                    stringResource(R.string.no_subscription)
                } else {
                    ""
                },
                quota = if (currentSubscription == null || usedBytes == null) {
                    null
                } else {
                    val progress = totalBytes?.takeIf { it > 0L }?.let { total ->
                        (usedBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                    }
                    SubscriptionQuotaUiState(
                        label = stringResource(R.string.subscription_traffic_used),
                        value = if (totalBytes != null) {
                            stringResource(R.string.quota_used_value, formatBytes(usedBytes), formatBytes(totalBytes))
                        } else {
                            formatBytes(usedBytes)
                        },
                        percentText = progress?.let {
                            String.format(platformLocale, "%.1f%%", it * 100f)
                        },
                        progress = progress,
                        note = if (dailyUsedBytes != null && dailyTotalBytes != null) {
                            stringResource(R.string.quota_daily_used, formatBytes(dailyUsedBytes), formatBytes(dailyTotalBytes))
                        } else {
                            null
                        },
                    )
                },
                metaItems = if (currentSubscription == null) {
                    emptyList()
                } else {
                    buildList {
                        currentSubscription.fetchedAtEpochSeconds?.let { fetchedAt ->
                            add(
                                SubscriptionMetaItem(
                                    label = stringResource(R.string.subscription_updated_label),
                                    value = formatEpochSeconds(fetchedAt),
                                ),
                            )
                        }
                        add(
                            SubscriptionMetaItem(
                                label = stringResource(R.string.subscription_auto_refresh_label),
                                value = stringResource(
                                    R.string.subscription_auto_refresh_every_hours,
                                    LegacySubscriptionRepository.automaticRefreshIntervalHours(currentSubscription),
                                ),
                            ),
                        )
                    }
                },
                autoRefreshNote = if (currentSubscription == null) {
                    null
                } else {
                    stringResource(R.string.subscription_auto_refresh_note)
                },
                importing = importingSubscription,
                provisioning = provisioningSubscription,
                errorMessage = subscriptionError?.let { stringResource(subscriptionErrorResource(it)) }
                    ?: if (provisionSettingsError) stringResource(R.string.provisioning_failed) else null,
                editorVisible = subscriptionEditorVisible,
            )
            val activeSnapshotEndpoint = currentSubscription?.endpoints
                ?.firstOrNull { it.id == snapshot.endpointId }
            val activeEndpointIsReserve = snapshot.phase.isTunnelActive() &&
                activeSnapshotEndpoint?.let(TransportFailoverPolicy::isReserveTransport) == true
            val activeIsVkturn = snapshot.phase.isTunnelActive() &&
                TransportFailoverPolicy.isVkturnCandidateId(snapshot.endpointId)
            val activeFeatureText = listOfNotNull(
                if (activeIsVkturn) {
                    stringResource(R.string.vkturn_fallback_active)
                } else if (activeEndpointIsReserve) {
                    stringResource(R.string.reserve_transport_active)
                } else {
                    null
                },
                if (settingsState.killSwitchEnabled) stringResource(R.string.kill_switch_active_short) else null,
            ).joinToString(" · ").ifBlank { null }
            val splitPillState = SplitTunnelPillState(
                appsActive = settingsState.splitTunnelAppsEnabled,
                appsMode = settingsState.splitTunnelAppsMode,
                domainsActive = settingsState.splitTunnelDomainsEnabled,
                domainsMode = settingsState.splitTunnelDomainsMode,
                appsLabel = stringResource(R.string.split_tunnel_tab_apps),
                domainsLabel = stringResource(R.string.split_tunnel_tab_domains),
                excludeBadge = stringResource(R.string.split_pill_mode_except),
                includeBadge = stringResource(R.string.split_pill_mode_only),
                contentDescription = stringResource(R.string.split_tunnel_title),
            )
            PlexusVpnTheme(themeMode = settingsState.themeMode) {
                val forcedSignIn = subscription == null && (!authSignedIn || authFailed || provisionFailed)
                val requestedSignIn = signInRequested && !authSignedIn
                if ((forcedSignIn || requestedSignIn) && registrationRequested) {
                    RegistrationScreen(
                        busy = registrationBusy,
                        failed = registrationFailed,
                        passwordPolicyError = registrationPolicyError,
                        success = registrationSuccess,
                        onRegister = ::performRegistration,
                        onBackToSignIn = ::closeRegistration,
                    )
                } else if (forcedSignIn || requestedSignIn) {
                    SignInScreen(
                        googleClientId = authGoogleClientId,
                        busy = authBusy,
                        provisioning = authBusy && authSignedIn,
                        error = authFailed,
                        sessionExpired = authSessionExpired,
                        provisioningError = provisionFailed,
                        onPasswordSignIn = ::passwordSignIn,
                        onGoogleToken = ::googleSignIn,
                        onGoogleFailure = { authFailed = true },
                        onRetryProvisioning = ::retryProvisioning,
                        onCreateAccount = {
                            authFailed = false
                            registrationRequested = true
                        },
                        onClose = if (requestedSignIn && !forcedSignIn) {
                            {
                                signInRequested = false
                                authFailed = false
                                authSessionExpired = false
                            }
                        } else {
                            null
                        },
                    )
                } else if (trafficStatsVisible) {
                    DisposableEffect(Unit) {
                        val previousOrientation = requestedOrientation
                        if (resources.configuration.smallestScreenWidthDp < 600) {
                            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        }
                        onDispose { requestedOrientation = previousOrientation }
                    }
                    TrafficStatsScreen(
                        strings = TrafficStatsStrings(
                            title = stringResource(R.string.traffic_title),
                            back = stringResource(R.string.back),
                            vpnLabel = stringResource(R.string.traffic_vpn_label),
                            bypassLabel = stringResource(R.string.traffic_bypass_label),
                            emptyText = stringResource(R.string.traffic_empty),
                            periodDay = stringResource(R.string.traffic_period_day),
                            periodMonth = stringResource(R.string.traffic_period_month),
                            periodQuarter = stringResource(R.string.traffic_period_quarter),
                            periodAll = stringResource(R.string.traffic_period_all),
                            erase = stringResource(R.string.traffic_erase),
                            eraseConfirmTitle = stringResource(R.string.traffic_erase_confirm_title),
                            eraseConfirmBody = stringResource(R.string.traffic_erase_confirm_body),
                            eraseConfirmAction = stringResource(R.string.traffic_erase_confirm_action),
                            cancel = stringResource(R.string.cancel),
                            chartHint = stringResource(R.string.traffic_chart_hint),
                            zoomIn = stringResource(R.string.traffic_zoom_in),
                            zoomOut = stringResource(R.string.traffic_zoom_out),
                        ),
                        quarterHours = trafficQuarterHours,
                        days = trafficDays,
                        months = trafficMonths,
                        nowEpochSec = trafficNowSec,
                        formatBytes = ::formatBytes,
                        formatTick = ::formatTrafficTick,
                        formatRange = ::formatTrafficRange,
                        onBack = { trafficStatsVisible = false },
                        onErase = ::eraseTrafficStats,
                    )
                } else if (settingsVisible) {
                    SettingsScreen(
                        strings = settingsStrings,
                        state = settingsState.copy(
                            tunnelActive = snapshot.phase.isTunnelActive(),
                            hardLockdownEnabled = currentHardLockdownState(),
                            alwaysOnEnabled = currentAlwaysOnState(),
                            batteryOptimizationExempt = batteryOptimizationExempt,
                            splitTunnelSyncBusy = splitTunnelSyncBusy,
                            splitTunnelSyncError = splitTunnelSyncError,
                            splitTunnelAppsEnabled = splitDraftNow?.appsEnabled ?: settingsState.splitTunnelAppsEnabled,
                            splitTunnelAppsMode = splitDraftNow?.appsMode ?: settingsState.splitTunnelAppsMode,
                            splitTunnelDomainsEnabled = splitDraftNow?.domainsEnabled ?: settingsState.splitTunnelDomainsEnabled,
                            splitTunnelDomainsMode = splitDraftNow?.domainsMode ?: settingsState.splitTunnelDomainsMode,
                            splitTunnelExclusions = splitDraftNow?.exclusions ?: settingsState.splitTunnelExclusions,
                            splitTunnelInclusions = splitDraftNow?.inclusions ?: settingsState.splitTunnelInclusions,
                            countryPresetEnabled = splitDraftNow?.countryPresetEnabled ?: settingsState.countryPresetEnabled,
                            domainBypassEnabled = splitDraftNow?.domainBypassEnabled ?: settingsState.domainBypassEnabled,
                            splitTunnelApplyPending = splitTunnelApplyPendingNow(),
                        ),
                        capabilities = AndroidCapabilityMatrix.capabilities,
                        onBack = { settingsVisible = false },
                        onThemeModeChange = ::setThemeMode,
                        onLanguageChange = ::setLanguage,
                        onSplitTunnelAppsEnabledChange = ::draftSetAppsEnabled,
                        onSplitTunnelAppsModeChange = ::draftSetAppsMode,
                        onSplitTunnelDomainsEnabledChange = ::draftSetDomainsEnabled,
                        onSplitTunnelDomainsModeChange = ::draftSetDomainsMode,
                        onSplitTunnelAppToggle = ::draftToggleApp,
                        onSplitTunnelSyncEnabledChange = ::setSplitTunnelSyncEnabled,
                        onCountryPresetChange = ::draftSetCountryPreset,
                        onDomainBypassChange = ::draftSetDomainBypass,
                        onDnsFilterEnabledChange = ::setDnsFilterEnabled,
                        onDnsFilterAdsTrackersEnabledChange = ::setDnsFilterAdsTrackersEnabled,
                        onDnsFilterThreatsEnabledChange = ::setDnsFilterThreatsEnabled,
                        dnsFilterAllowlistSaving = dnsFilterAllowlistSaving,
                        dnsFilterAllowlistSaveError = dnsFilterAllowlistSaveError,
                        onDnsFilterAllowlistSave = ::saveDnsFilterAllowlist,
                        countryPresetAvailable = countryPresetAvailableNow,
                        countryPresetFlag = countryPresetFlagEmoji,
                        domainBypassAtoms = domainBypassAtomsDisplay,
                        includeDomainAtoms = includeDomainAtomsDisplay,
                        domainBypassSaveError = domainBypassSaveError,
                        onSplitTunnelDomainAdd = ::draftAddDomainAtom,
                        onSplitTunnelDomainRemove = ::draftRemoveDomainAtom,
                        onSplitTunnelDomainSave = ::draftSaveDomainRules,
                        onSplitTunnelApply = ::applySplitTunnelDraft,
                        onKillSwitchEnabledChange = ::setKillSwitchEnabled,
                        onOpenSystemVpnSettings = ::openSystemVpnSettings,
                        onBatteryOptimizationAction = ::openBatteryOptimizationSettings,
                        onNightSaverEnabledChange = ::setNightSaverEnabled,
                        onNightSaverWindowChange = ::setNightSaverWindow,
                        onNightSaverTrafficLimitEnabledChange = ::setNightSaverTrafficLimitEnabled,
                        onNightSaverAppToggle = ::setNightSaverAppAllowed,
                        onDiagnosticsVerboseEnabledChange = ::setDiagnosticsVerboseEnabled,
                        onAvailabilityReportingEnabledChange = ::setAvailabilityReportingEnabled,
                        onShowConnectionRouteChange = ::setShowConnectionRoute,
                        onExportDiagnostics = ::exportDiagnosticsLog,
                        onOpenTrafficStats = ::openTrafficStats,
                        feedbackState = feedbackState.copy(authenticated = authSignedIn),
                        onFeedbackTextChange = ::setFeedbackText,
                        onFeedbackAttachDiagnosticsChange = ::setFeedbackAttachDiagnostics,
                        onAddFeedbackScreenshots = ::pickFeedbackScreenshots,
                        onRemoveFeedbackScreenshot = ::removeFeedbackScreenshot,
                        onSendFeedback = ::sendFeedback,
                        onFeedbackSignIn = ::requestSignInForFeedback,
                        subscriptionState = subscriptionSettingsState,
                        onSubscriptionEditorVisibilityChange = { visible ->
                            subscriptionEditorVisible = visible
                            if (visible) subscriptionError = null
                        },
                        onImportSubscription = ::importSubscription,
                        onDeleteSubscription = ::deleteSubscription,
                        onCopySubscriptionUrl = ::copySubscriptionUrlToClipboard,
                        onProvisionSubscription = ::provisionSubscriptionFromSettings,
                        onDeleteAccount = ::openAccountDeletion,
                        onSignOut = ::signOutAndWipeLocalProfile,
                        page = settingsPage,
                        onPageChange = { page ->
                            if (page == SettingsPage.Home && settingsRootPage != SettingsPage.Home &&
                                settingsPage == settingsRootPage
                            ) {
                                // A shortcut-entered settings session (feature pill,
                                // reliability banner) is rooted at its detail page:
                                // backing out of the root leaves the settings instead
                                // of teleporting the user into a home screen they
                                // never entered through.
                                settingsVisible = false
                            } else {
                                settingsPage = page
                                if (page != SettingsPage.Subscription) subscriptionEditorVisible = false
                            }
                        },
                        homeScrollState = settingsHomeScrollState,
                        versionText = "Plexus VPN " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                        onVersionClick = ::checkForAppUpdateManually,
                        vkturnOptInVisible = VkTurnHarvesterProviders.present && experimentalRevealed,
                        vkturnOptInChecked = vkturnOptIn,
                        onVkturnOptInClick = ::onVkturnOptInClick,
                        onVersionLongClick = ::onVersionLongClick,
                    )
                } else {
                    MainConnectScreen(
                        strings = strings,
                        snapshot = snapshot,
                        errorMessage = errorMessage,
                        endpoints = displayEndpoints,
                        quickSwitchEndpoints = quickSwitchEndpoints,
                        selectedEndpointId = uiSelectedEndpointId,
                        automaticFastestEuSelected = automaticFastestEuSelected,
                        automaticFastestEuTargetId = automaticFastestEuTarget?.id,
                        hasSubscription = currentSubscription != null,
                        refreshingSubscription = refreshingSubscription,
                        profileTitle = currentSubscription?.profileTitle ?: currentSubscription?.let { fallbackProfileTitle },
                        quotaText = quotaText,
                        quotaProgress = quotaProgress,
                        quotaExpiresText = quotaExpiresText,
                        refreshNotice = refreshNoticeText,
                        onRefreshNoticeDismiss = { dismissedRefreshError = refreshError },
                        connectGlyph = connectGlyph,
                        splitPill = splitPillState,
                        onSplitPillClick = {
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = currentHardLockdownState(),
                                alwaysOnEnabled = currentAlwaysOnState(),
                                batteryOptimizationExempt = batteryOptimizationExempt,
                            )
                            settingsPage = SettingsPage.SplitTunneling
                            settingsRootPage = SettingsPage.SplitTunneling
                            settingsVisible = true
                        },
                        activeFeatureText = activeFeatureText,
                        onActiveFeatureClick = {
                            val targetPage = if (settingsState.killSwitchEnabled) {
                                SettingsPage.KillSwitch
                            } else {
                                SettingsPage.Reliability
                            }
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = currentHardLockdownState(),
                                alwaysOnEnabled = currentAlwaysOnState(),
                                batteryOptimizationExempt = batteryOptimizationExempt,
                            )
                            settingsPage = targetPage
                            settingsRootPage = targetPage
                            settingsVisible = true
                        },
                        sessionStats = sessionStats,
                        trafficAxisLabels = trafficNowSec.let { nowSec ->
                            listOf(-24L, -18L, -12L, -6L, 0L).map { offsetHours ->
                                java.time.Instant.ofEpochSecond(nowSec + offsetHours * 3600L)
                                    .atZone(java.time.ZoneId.systemDefault())
                                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                            }
                        },
                        trafficMini = run {
                            val nowSec = trafficNowSec
                            val startSec = nowSec - 24L * 3600L
                            val totals = TrafficBuckets.toChartBars(trafficQuarterHours, startSec, nowSec, 24)
                            val proxySum = totals.fold(0L) { acc, t -> acc + t.proxyTotal }
                            val bypassSum = totals.fold(0L) { acc, t -> acc + t.bypassTotal }
                            TrafficMiniUiState(
                                title = stringResource(R.string.traffic_mini_title),
                                scaleText = formatBytes(totals.maxOf { it.proxyTotal + it.bypassTotal }),
                                proxyText = formatBytes(proxySum),
                                bypassText = formatBytes(bypassSum),
                                emptyText = stringResource(R.string.traffic_empty),
                                proxyLabel = stringResource(R.string.traffic_vpn_label),
                                bypassLabel = stringResource(R.string.traffic_bypass_label),
                                bars = totals.map { TrafficChartBar(it.proxyTotal, it.bypassTotal) },
                            )
                        },
                        onTrafficClick = ::openTrafficStats,
                        appUpdateState = appUpdateState,
                        appUpdateStrings = appUpdateStrings,
                        batteryOptimizationExempt = batteryOptimizationExempt,
                        onReliabilityClick = {
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = currentHardLockdownState(),
                                alwaysOnEnabled = currentAlwaysOnState(),
                                batteryOptimizationExempt = batteryOptimizationExempt,
                            )
                            settingsPage = SettingsPage.Reliability
                            settingsRootPage = SettingsPage.Reliability
                            settingsVisible = true
                        },
                        alwaysOnHintVisible = alwaysOnHintVisible,
                        onAlwaysOnHintClick = {
                            noteAlwaysOnHintInteraction()
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = currentHardLockdownState(),
                                alwaysOnEnabled = currentAlwaysOnState(),
                                batteryOptimizationExempt = batteryOptimizationExempt,
                            )
                            settingsPage = SettingsPage.Reliability
                            settingsRootPage = SettingsPage.Reliability
                            settingsVisible = true
                        },
                        onAlwaysOnHintDismiss = ::noteAlwaysOnHintInteraction,
                        onAppUpdatePrimaryClick = ::onAppUpdatePrimaryClick,
                        onAppUpdateCancelClick = ::cancelAppUpdateDownload,
                        speedTestStates = displayEndpoints.associate { row ->
                            // Rows are logical exits whose representative flips to the active technical
                            // endpoint while the measurement tunnel is up; the state key stays the
                            // click-time endpoint id. Resolve through same-exit matching so the spinner
                            // and live gauge survive the representative switch.
                            row.id to (speedTestStates[row.id]
                                ?: speedTestStates.entries.firstOrNull { (key, _) -> sameLogicalExit(key, row.id) }?.value
                                ?: SpeedTestRowState.Idle)
                        },
                        speedTestSizeBytes = speedTestSizeBytes,
                        speedTestSizeChoices = speedTestSizeChoices(),
                        onSpeedTestSizeChange = { speedTestSizeBytes = it },
                        onStartSpeedTest = ::startSpeedTest,
                        onConnectClick = ::toggleTunnel,
                        pausedUntilText = if (pausedUntilEpochMs > System.currentTimeMillis()) {
                            stringResource(R.string.paused_until, formatTimeOfDay(pausedUntilEpochMs))
                        } else {
                            null
                        },
                        onPauseClick = { showPauseDialog = true },
                        onSelectEndpoint = { selectEndpoint(it, userInitiated = true) },
                        onOpenSubscriptionSettings = {
                            settingsPage = SettingsPage.Subscription
                            settingsRootPage = SettingsPage.Subscription
                            // The account-driven Get-configuration action is the primary
                            // path now — land on the choice view, not the URL editor.
                            subscriptionEditorVisible = false
                            subscriptionError = null
                            settingsVisible = true
                        },
                        onRefreshSubscription = { refreshSubscription(notifyUser = true) },
                        showConnectionRoute = settingsState.showConnectionRoute,
                        activeRouteEndpoint = currentSubscription?.endpoints
                            ?.firstOrNull { it.id == snapshot.endpointId }
                            ?.let { localizeEndpointTitle(it) },
                        // Live verification latency is honest only while the
                        // tunnel verifiably carries traffic — in transitional
                        // phases a stale sample would describe a dead lane.
                        activeRouteLatencyMs = verificationLatencyMs?.takeIf {
                            snapshot.phase == ConnectionPhase.Connected || snapshot.phase == ConnectionPhase.Degraded
                        },
                        onSettingsClick = {
                            settingsState = settingsState.copy(
                                tunnelActive = snapshot.phase.isTunnelActive(),
                                hardLockdownEnabled = currentHardLockdownState(),
                                alwaysOnEnabled = currentAlwaysOnState(),
                                batteryOptimizationExempt = batteryOptimizationExempt,
                            )
                            settingsPage = SettingsPage.Home
                            settingsRootPage = SettingsPage.Home
                            settingsVisible = true
                        },
                    )
                }
                if (showVpnDisclosure) {
                    PlexusAlertDialog(
                        onDismissRequest = ::dismissVpnDisclosure,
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
                            TextButton(onClick = ::dismissVpnDisclosure) {
                                Text(stringResource(R.string.vpn_disclosure_not_now))
                            }
                        },
                    )
                }
                if (showVkturnConsent) {
                    PlexusAlertDialog(
                        onDismissRequest = ::onVkturnConsentDeclined,
                        title = { Text(stringResource(R.string.vkturn_consent_title)) },
                        text = {
                            Column {
                                if (vkturnConsentContextual) {
                                    Text(stringResource(R.string.vkturn_consent_contextual_lead))
                                }
                                Text(stringResource(R.string.vkturn_consent_body))
                                Row(
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { vkturnConsentChecked = !vkturnConsentChecked }
                                        .padding(top = 8.dp),
                                ) {
                                    androidx.compose.material3.Checkbox(
                                        checked = vkturnConsentChecked,
                                        onCheckedChange = { vkturnConsentChecked = it },
                                    )
                                    Text(stringResource(R.string.vkturn_consent_checkbox))
                                }
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = vkturnConsentChecked,
                                onClick = ::onVkturnConsentConfirmed,
                            ) {
                                Text(stringResource(R.string.vkturn_enable))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = ::onVkturnConsentDeclined) {
                                Text(stringResource(R.string.cancel))
                            }
                        },
                    )
                }
                if (showAvailabilityPrompt) {
                    PlexusAlertDialog(
                        onDismissRequest = { showAvailabilityPrompt = false },
                        title = { Text(stringResource(R.string.availability_prompt_title)) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.availability_prompt_body))
                                Text(stringResource(R.string.availability_prompt_body2))
                                Text(stringResource(R.string.availability_prompt_note))
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                showAvailabilityPrompt = false
                                setAvailabilityReportingEnabled(true)
                            }) {
                                Text(stringResource(R.string.availability_prompt_enable))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showAvailabilityPrompt = false }) {
                                Text(stringResource(R.string.availability_prompt_decline))
                            }
                        },
                    )
                }
                if (showPauseDialog) {
                    var pauseFraction by remember { mutableFloatStateOf(PauseSliderScale.minutesToPos(49)) }
                    val pauseMinutes = PauseSliderScale.posToMinutes(pauseFraction)
                    PlexusAlertDialog(
                        onDismissRequest = { showPauseDialog = false },
                        title = { Text(stringResource(R.string.pause_vpn_title)) },
                        text = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                PauseValuePill(
                                    minutes = pauseMinutes,
                                    hourUnit = stringResource(R.string.pause_pill_hour_unit),
                                    minuteUnit = stringResource(R.string.pause_pill_minute_unit),
                                )
                                PauseSliderField(
                                    fraction = pauseFraction,
                                    onFractionChange = { pauseFraction = it },
                                    tickLabels = listOf(
                                        stringResource(R.string.pause_tick_minutes, 5),
                                        stringResource(R.string.pause_tick_minutes, 15),
                                        stringResource(R.string.pause_tick_minutes, 30),
                                        stringResource(R.string.pause_tick_hours, 1),
                                        stringResource(R.string.pause_tick_hours, 2),
                                        stringResource(R.string.pause_tick_hours, 4),
                                        stringResource(R.string.pause_tick_hours, 8),
                                    ),
                                    modifier = Modifier.padding(top = 18.dp),
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showPauseDialog = false
                                pauseTunnel(System.currentTimeMillis() + pauseMinutes * 60_000L)
                            }) {
                                Text(stringResource(R.string.pause))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPauseDialog = false }) {
                                Text(stringResource(R.string.cancel))
                            }
                        },
                    )
                }
                if (splitTunnelConflictState != null) {
                    PlexusAlertDialog(
                        onDismissRequest = { splitTunnelConflictState = null },
                        title = { Text(stringResource(R.string.split_tunnel_sync_conflict_title)) },
                        text = { Text(stringResource(R.string.split_tunnel_sync_conflict_body)) },
                        confirmButton = {
                            TextButton(onClick = { resolveSplitTunnelConflict(download = true) }) {
                                Text(stringResource(R.string.split_tunnel_sync_download))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { resolveSplitTunnelConflict(download = false) }) {
                                Text(stringResource(R.string.split_tunnel_sync_upload))
                            }
                        },
                    )
                }
                val dialogUpdateState = appUpdateState
                if (appUpdateDialogVisible && dialogUpdateState != null) {
                    fun String.withUpdateVersion(): String = replace("%1\$s", dialogUpdateState.version)
                    val updateDialogTitle = when (dialogUpdateState.stage) {
                        AppUpdateStage.Available -> appUpdateStrings.availableTitle.withUpdateVersion()
                        AppUpdateStage.Downloading -> appUpdateStrings.downloadingTitle
                        AppUpdateStage.Verifying -> appUpdateStrings.verifyingTitle
                        AppUpdateStage.ReadyToInstall -> if (dialogUpdateState.installPermissionRequired) {
                            appUpdateStrings.permissionTitle
                        } else {
                            appUpdateStrings.readyTitle
                        }
                        AppUpdateStage.Failed -> appUpdateStrings.failedTitle
                    }
                    val updateDialogBody = when (dialogUpdateState.stage) {
                        AppUpdateStage.Available -> appUpdateStrings.availableBody.withUpdateVersion()
                        AppUpdateStage.Downloading -> dialogUpdateState.progressText
                        AppUpdateStage.Verifying -> null
                        AppUpdateStage.ReadyToInstall -> if (dialogUpdateState.installPermissionRequired) {
                            appUpdateStrings.permissionBody
                        } else {
                            appUpdateStrings.readyBody.withUpdateVersion()
                        }
                        AppUpdateStage.Failed -> appUpdateStrings.failedBody
                    }
                    PlexusAlertDialog(
                        onDismissRequest = { appUpdateDialogVisible = false },
                        title = { Text(updateDialogTitle) },
                        text = updateDialogBody?.takeIf { it.isNotBlank() }?.let { bodyText ->
                            { Text(bodyText) }
                        },
                        confirmButton = {
                            when (dialogUpdateState.stage) {
                                AppUpdateStage.Available -> Button(onClick = ::onAppUpdatePrimaryClick) {
                                    Text(appUpdateStrings.download)
                                }
                                AppUpdateStage.Downloading -> TextButton(onClick = {
                                    cancelAppUpdateDownload()
                                    appUpdateDialogVisible = false
                                }) {
                                    Text(appUpdateStrings.cancel)
                                }
                                AppUpdateStage.Verifying -> Unit
                                AppUpdateStage.ReadyToInstall -> Button(onClick = ::onAppUpdatePrimaryClick) {
                                    Text(if (dialogUpdateState.installPermissionRequired) appUpdateStrings.openSettings else appUpdateStrings.install)
                                }
                                AppUpdateStage.Failed -> Button(onClick = ::onAppUpdatePrimaryClick) {
                                    Text(appUpdateStrings.retry)
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { appUpdateDialogVisible = false }) {
                                Text(stringResource(R.string.update_not_now))
                            }
                        },
                    )
                }
            }
            if (entrySplashVisible) {
                EntrySplashOverlay(artwork = splashArtwork) { entrySplashVisible = false }
            }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerProviderBaselineNetworkCallback()
        startEndpointPingLoop()
        startSubscriptionRefreshLoop()
        resumeAppUpdateObservation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVkturnConsentIntent(intent)
    }

    private fun handleVkturnConsentIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                ing.plexus.vpn.vkturn.VkturnConsentNotifier.ExtraVkturnConsentRequest, false) == true) {
            intent.removeExtra(ing.plexus.vpn.vkturn.VkturnConsentNotifier.ExtraVkturnConsentRequest)
            maybeShowVkturnConsentPrompt()
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        handleVkturnConsentIntent(intent)
        maybeShowVkturnConsentPrompt()
        pausedUntilEpochMs = settingsStore.vpnPauseUntil()
        updateSessionStats()
        syncSessionStatsTicker()
        refreshNetworkCountryIso()
        maybeScheduleProviderBaseline()
        maybeMaterializeCountryPreset()
        checkForAppUpdate()
        refreshSubscriptionIfDue()
        ensureAuthBearer()
        refreshBatteryOptimizationState()
        // Returning from the system VPN settings is the enrollment round trip:
        // the reliability page is usually still open underneath and must not
        // keep rendering the pre-departure enrollment state while the service
        // monitor has not sampled the toggle yet.
        settingsState = settingsState.copy(
            tunnelActive = snapshot.phase.isTunnelActive(),
            hardLockdownEnabled = currentHardLockdownState(),
            alwaysOnEnabled = currentAlwaysOnState(),
            batteryOptimizationExempt = batteryOptimizationExempt,
        )
        refreshAlwaysOnHint()
        flushAvailabilityReports()
    }

    /** App-foreground availability flush: the service carries its own cadence
     *  while the tunnel runs, but evidence recorded during a total connect
     *  failure — the VPN never came up, the service loop may not even live —
     *  still needs a durable upload path. Measurement timestamps make lazy
     *  delivery lossless, so this is a best-effort trigger, not a schedule. */
    private fun flushAvailabilityReports() {
        if (!settingsStore.availabilityReportingEnabled()) return
        if (availabilityFlushJob?.isActive == true) return
        availabilityFlushJob = scope.launch {
            availabilityReporter().flush(BuildConfig.VERSION_NAME)
        }
    }

    override fun onPause() {
        activityResumed = false
        mainHandler.removeCallbacks(sessionStatsTickRunnable)
        sessionMetricsPollJob?.cancel()
        sessionMetricsPollJob = null
        super.onPause()
    }

    override fun onStop() {
        unregisterProviderBaselineNetworkCallback()
        endpointPingJob?.cancel()
        endpointPingJob = null
        subscriptionRefreshLoopJob?.cancel()
        subscriptionRefreshLoopJob = null
        appUpdatePollJob?.cancel()
        appUpdatePollJob = null
        cancelProviderBaselineMeasurement()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(StateSettingsVisible, settingsVisible)
        outState.putString(StateSettingsRootPage, settingsRootPage.name)
        outState.putBoolean(StateTrafficStatsVisible, trafficStatsVisible)
        outState.putString(StateSettingsPage, settingsPage.name)
        outState.putBoolean(StateSubscriptionEditorVisible, subscriptionEditorVisible)
    }

    override fun onDestroy() {
        TunnelStateBus.listener = null
        TunnelStateBus.sessionStatsListener = null
        mainHandler.removeCallbacks(sessionStatsTickRunnable)
        scope.cancel()
        super.onDestroy()
    }

    private fun migrateLegacyPlaintextSubscription(store: EncryptedSubscriptionStore) {
        val legacy = File(filesDir, "subscription-url.txt")
        if (!legacy.exists()) return
        // The plaintext file is deleted only after its content provably reached
        // encrypted storage (save commits synchronously and throws on failure);
        // otherwise the migration retries on the next launch instead of losing
        // the user's only subscription copy. Non-https or already-migrated
        // content needs no retry and is dropped immediately.
        val settled = runCatching {
            val url = legacy.readText().trim()
            when {
                !url.startsWith("https://") -> true
                store.load() != null -> true
                else -> {
                    store.save(SubscriptionSnapshot(subscriptionUrl = url))
                    true
                }
            }
        }.getOrDefault(false)
        if (settled) runCatching { legacy.delete() }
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

    private fun loadAuthProviders() {
        scope.launch {
            val clientId = withContext(Dispatchers.IO) { authClient.googleClientId() }
            authGoogleClientId = clientId
        }
    }

    private fun passwordSignIn(email: String, password: String) {
        authenticate { authClient.login(email, password) }
    }

    /** Registration submit: mint a fresh single-use ALTCHA proof for every attempt —
     * a rejected payload can never be replayed — then create the account. The solve
     * is a few hundred milliseconds of SHA-256 brute force on IO, invisible inside
     * the network round trip. */
    private fun performRegistration(name: String, handle: String, email: String, password: String) {
        if (registrationBusy) return
        registrationBusy = true
        registrationFailed = false
        registrationPolicyError = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val challenge = authClient.altchaChallenge()
                val proof = challenge?.let { AltchaSolver.solve(it) }
                if (proof == null) {
                    VpnAuthClient.RegisterResult.Failed
                } else {
                    authClient.register(email, password, name, handle, proof)
                }
            }
            registrationBusy = false
            when (result) {
                is VpnAuthClient.RegisterResult.Success -> registrationSuccess = true
                is VpnAuthClient.RegisterResult.PasswordPolicy -> registrationPolicyError = true
                else -> registrationFailed = true
            }
        }
    }

    private fun closeRegistration() {
        registrationRequested = false
        registrationFailed = false
        registrationPolicyError = false
        registrationSuccess = false
    }

    private fun googleSignIn(idToken: String) {
        authenticate { authClient.google(idToken) }
    }

    private fun requestSignInForFeedback() {
        signInProvisionsProfile = false
        authFailed = false
        authSessionExpired = false
        signInRequested = true
        loadAuthProviders()
    }

    private fun ensureAuthBearer() {
        if (!authSignedIn || bearerMigrationInProgress) return
        bearerMigrationInProgress = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { authClient.ensureBearer() }
            } finally {
                bearerMigrationInProgress = false
            }
        }
    }

    private fun authenticate(action: () -> Boolean) {
        if (authBusy) return
        authBusy = true
        authFailed = false
        authSessionExpired = false
        scope.launch {
            val success = withContext(Dispatchers.IO) { action() }
            if (success) {
                authSignedIn = true
                signInRequested = false
                authSessionExpired = false
                if (signInProvisionsProfile || subscription == null) {
                    bootstrapProvisionedSubscription()
                } else {
                    authBusy = false
                    authFailed = false
                }
                signInProvisionsProfile = true
                if (feedbackState.error == FeedbackSendError.SignInRequired) {
                    feedbackState = feedbackState.copy(error = null)
                }
            } else {
                authBusy = false
                authFailed = true
            }
        }
    }

    private data class ProvisionRun(
        val result: SubscriptionOperationResult?,
        val sessionExpired: Boolean = false,
    )

    // plexus-auth grants VPN_BASE synchronously, while core's cached
    // permission projection may lag for a few seconds. Retry the
    // bootstrap briefly before surfacing a false provisioning error.
    private suspend fun provisionWithRetries(): ProvisionRun {
        var last: SubscriptionOperationResult? = null
        repeat(3) { attempt ->
            when (val provision = authClient.provision()) {
                is VpnAuthClient.ProvisionResult.Success ->
                    last = repository.importSubscription(provision.subscriptionUrl)
                VpnAuthClient.ProvisionResult.Unauthorized ->
                    return ProvisionRun(null, sessionExpired = true)
                VpnAuthClient.ProvisionResult.Failed ->
                    last = null
            }
            if (last?.success == true) return ProvisionRun(last)
            if (attempt < 2) delay(2_000)
        }
        return ProvisionRun(last)
    }

    private fun handleExpiredAuthSession() {
        authSignedIn = false
        authFailed = false
        authSessionExpired = true
        provisionFailed = false
        provisionSettingsError = false
        signInRequested = true
        loadAuthProviders()
    }

    private fun bootstrapProvisionedSubscription() {
        authBusy = true
        scope.launch {
            val run = withContext(Dispatchers.IO) { provisionWithRetries() }
            authBusy = false
            val result = run.result
            when {
                run.sessionExpired -> handleExpiredAuthSession()
                result?.success == true -> {
                    subscription = result.snapshot
                    provisionVkturnDevicePeer(result.snapshot)
                    authFailed = false
                    authSessionExpired = false
                    provisionFailed = false
                    subscriptionError = null
                }
                else -> provisionFailed = true
            }
        }
    }

    /** Settings-triggered provisioning: the signed-in account's server-side
     *  VPN profile replaces (or installs) the local subscription. A signed-out
     *  user is routed through the sign-in screen first — a successful sign-in
     *  bootstraps the same profile. */
    private fun provisionSubscriptionFromSettings() {
        if (!authSignedIn) {
            signInProvisionsProfile = true
            signInRequested = true
            return
        }
        if (provisioningSubscription) return
        provisioningSubscription = true
        provisionSettingsError = false
        subscriptionError = null
        scope.launch {
            val run = withContext(Dispatchers.IO) { provisionWithRetries() }
            provisioningSubscription = false
            val result = run.result
            when {
                run.sessionExpired -> handleExpiredAuthSession()
                result?.success == true -> {
                    val reconnectTunnel = snapshot.phase.isTunnelActive()
                    subscription = result.snapshot
                    provisionVkturnDevicePeer(result.snapshot)
                    refreshError = null
                    dismissedRefreshError = null
                    subscriptionError = null
                    provisionSettingsError = false
                    subscriptionEditorVisible = false
                    if (reconnectTunnel) {
                        settingsVisible = false
                        settingsPage = SettingsPage.Home
                        connectTunnel()
                    }
                }
                else -> provisionSettingsError = true
            }
        }
    }

    private fun retryProvisioning() {
        if (!authSignedIn || subscription != null) return
        provisionFailed = false
        bootstrapProvisionedSubscription()
    }

    private fun signOutAndWipeLocalProfile() {
        VpnReliabilityController.markUserDisconnected(applicationContext)
        if (snapshot.phase.isTunnelActive()) {
            cancelSpeedTestMeasurement()
            startService(Intent(this, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStop))
        }
        scope.launch {
            withContext(Dispatchers.IO) { authClient.logout() }
            repository.removeSubscription()
            subscription = null
            authSignedIn = false
            authFailed = false
            authSessionExpired = false
            provisionFailed = false
            settingsVisible = false
            loadAuthProviders()
        }
    }

    private fun speedTestSizeChoices(): List<Pair<Long, String>> = listOf(
        1L * 1024 * 1024 to formatBytes(1L * 1024 * 1024),
        5L * 1024 * 1024 to formatBytes(5L * 1024 * 1024),
        10L * 1024 * 1024 to formatBytes(10L * 1024 * 1024),
        25L * 1024 * 1024 to formatBytes(25L * 1024 * 1024),
    )

    /** Entry point of a per-endpoint measurement. An already-running tunnel on
     *  this endpoint measures immediately; otherwise the tunnel first (re)connects
     *  to the target and the measurement fires once Connected — the pending arm is
     *  consumed in the snapshot listener. */
    private fun startSpeedTest(endpointId: String) {
        // A measurement that is still pending or running owns the current tunnel
        // state, so capturing it as the "pre-test" state would chain the wrong
        // restore: rapid A-then-B switching must restore what the user had before
        // measurement A, not the transient tunnel measurement A created.
        val inheritedRestore = pendingSpeedTestRestore ?: activeSpeedTestRestore
        cancelSpeedTestMeasurement()
        val activeHere = snapshot.phase.isTunnelActive() && sameLogicalExit(snapshot.endpointId, endpointId)
        val restore = if (activeHere) {
            null
        } else {
            inheritedRestore ?: SpeedTestRestore(
                tunnelWasActive = snapshot.phase.isTunnelActive(),
                selectedEndpointId = subscription?.selectedEndpointId,
            )
        }
        if (!activeHere && subscription?.selectedEndpointId != endpointId) {
            selectEndpoint(endpointId, invalidateSpeedTest = false)
        }
        pendingSpeedTestEndpointId = endpointId.takeUnless { activeHere }
        pendingSpeedTestObservedReconnect = false
        pendingSpeedTestRestore = restore
        speedTestStates = speedTestStates + (endpointId to SpeedTestRowState.Connecting)
        if (activeHere) {
            runSpeedTest(endpointId, restore = null)
            return
        }
        if (!snapshot.phase.isTunnelActive()) {
            if (!vpnDisclosureAccepted()) {
                showVpnDisclosure = true
            } else {
                beginVpnConsent()
            }
        }
    }

    private fun runSpeedTest(endpointId: String, restore: SpeedTestRestore?) {
        speedTestJob?.cancel()
        activeSpeedTestRestore = restore
        val evidenceStart = ThroughputEvidenceAttribution.beginSpeedTest(
            activeEndpointId = snapshot.endpointId,
            networkKey = networkIdentityProvider.currentNetworkKey(),
            tunnelActive = snapshot.phase.isTunnelActive(),
        )
        TunnelStateBus.explicitThroughputMeasurementActive = true
        speedTestJob = scope.launch {
            val job = coroutineContext.job
            try {
                val baselineMbps = currentProviderBaselineMbps()
                speedTestStates = speedTestStates + (endpointId to SpeedTestRowState.Measuring(0f, baselineMbps = baselineMbps))
                val result = runCatching {
                    val warmupBytes = (speedTestSizeBytes / 4).coerceAtMost(SpeedTestWarmupCapBytes)
                    TunnelSpeedTester.measure(speedTestSizeBytes - warmupBytes, warmupBytes = warmupBytes) { progress, liveMbps ->
                        speedTestStates = speedTestStates + (endpointId to SpeedTestRowState.Measuring(progress, liveMbps, baselineMbps))
                    }
                }
                if (!coroutineContext.isActive) return@launch
                speedTestStates = speedTestStates + (endpointId to result.fold(
                    onSuccess = { measurement ->
                        recordSpeedTestEvidence(evidenceStart, measurement)
                        SpeedTestRowState.Result(measurement.mbps, baselineMbps)
                    },
                    onFailure = { SpeedTestRowState.Failed },
                ))
            } finally {
                if (speedTestJob == job) {
                    speedTestJob = null
                    activeSpeedTestRestore = null
                    TunnelStateBus.explicitThroughputMeasurementActive = false
                    restoreTunnelAfterSpeedTest(restore)
                }
            }
        }
    }

    private fun recordSpeedTestEvidence(
        evidenceStart: ThroughputMeasurementAttribution?,
        measurement: TunnelSpeedTester.Result,
    ) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val attribution = ThroughputEvidenceAttribution.completeSpeedTest(
            start = evidenceStart,
            activeEndpointId = snapshot.endpointId,
            networkKey = networkKey,
            tunnelActive = snapshot.phase.isTunnelActive(),
        ) ?: return
        val siblingIds = ThroughputEvidenceAttribution.siblingEndpointIds(
            subscription?.endpoints.orEmpty(),
            attribution.endpointId,
        ) ?: return
        healthRepository.recordThroughputSample(
            endpointId = attribution.endpointId,
            networkKey = attribution.networkKey,
            bytes = measurement.bytes,
            durationMs = measurement.elapsedMs,
            source = ThroughputSampleSource.ExplicitSpeedTest,
            siblingEndpointIds = siblingIds,
            baselineReferenceMbps = currentProviderBaselineMbps(),
        )
        healthRecords = healthStore.load()
    }

    private fun restoreTunnelAfterSpeedTest(restore: SpeedTestRestore?) {
        restore ?: return
        if (!restore.tunnelWasActive) {
            startService(
                Intent(this, PlexusVpnService::class.java)
                    .setAction(PlexusVpnService.ActionStop)
                    .putExtra(PlexusVpnService.ExtraMarkDesiredOff, false),
            )
            return
        }
        val selectedBefore = restore.selectedEndpointId ?: return
        if (subscription?.selectedEndpointId != selectedBefore || snapshot.endpointId != selectedBefore) {
            selectEndpoint(selectedBefore, invalidateSpeedTest = false)
        }
    }

    private fun cancelSpeedTestMeasurement() {
        speedTestJob?.cancel()
        speedTestJob = null
        TunnelStateBus.explicitThroughputMeasurementActive = false
        pendingSpeedTestEndpointId = null
        pendingSpeedTestObservedReconnect = false
        pendingSpeedTestRestore = null
        activeSpeedTestRestore = null
        // An interrupted measurement keeps its last live value as the row's
        // result instead of being thrown away entirely: the live figure is a
        // cumulative average over the bytes actually transferred (warmup
        // excluded), so it is an honest — merely shorter — measurement. Only
        // rows cancelled before their first live value (or while still
        // connecting) fall back to idle.
        speedTestStates = speedTestStates.mapValues { (_, state) ->
            val measuring = state as? SpeedTestRowState.Measuring
            val measuredMbps = measuring?.mbps
            when {
                measuring != null && measuredMbps != null ->
                    SpeedTestRowState.Result(measuredMbps, measuring.baselineMbps)
                state is SpeedTestRowState.Connecting || state is SpeedTestRowState.Measuring ->
                    SpeedTestRowState.Idle
                else -> state
            }
        }
    }

    private data class SpeedTestRestore(
        val tunnelWasActive: Boolean,
        val selectedEndpointId: String?,
    )

    private fun sameLogicalExit(firstId: String?, secondId: String?): Boolean {
        if (firstId == null || secondId == null) return false
        if (firstId == secondId) return true
        val endpoints = subscription?.endpoints.orEmpty()
        val first = endpoints.firstOrNull { it.id == firstId } ?: return false
        val second = endpoints.firstOrNull { it.id == secondId } ?: return false
        return TransportFailoverPolicy.sameExit(first, second)
    }

    private fun currentProviderBaselineMbps(): Double? {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        if (!networkIdentityProvider.currentPhysicalNetworkIsNonRoaming()) return null
        return providerBaselineMbps.takeIf { providerBaselineNetworkKey == networkKey }
    }

    /** Foreground entry-RTT refresh. Probes are skipped only while a speedtest
     *  is loading the path — that measurement genuinely saturates the radio.
     *  They deliberately run through tunnel churn: reconnecting means the
     *  tunnel is down and the direct path is nearly idle, so those samples are
     *  honest — while pausing for churn starved the display exactly on the
     *  flaky networks where users compare rows most. */
    private fun startEndpointPingLoop() {
        if (endpointPingJob?.isActive == true) return
        endpointPingJob = scope.launch {
            var seedNetworkKey: String? = null
            while (isActive) {
                val current = subscription
                // Entry RTTs are a property of the network they were measured
                // on: switching wifi<->mobile invalidates every cached value,
                // and the journal reseeds whatever the new network knows.
                val networkKey = networkIdentityProvider.currentNetworkKey()
                if (networkKey != seedNetworkKey) {
                    endpointPings = emptyMap()
                    endpointPingWindows.clear()
                    if (current != null) {
                        seedEndpointPingsFromJournal(current.endpoints)
                        seedNetworkKey = networkKey
                    }
                }
                val measurementActive = speedTestStates.values.any {
                    it is SpeedTestRowState.Connecting || it is SpeedTestRowState.Measuring
                }
                if (current != null && !measurementActive) {
                    probeAllEntryGroups(current.endpoints)
                }
                delay(EndpointPingRefreshMs)
            }
        }
    }

    /** Probes one variant per physical entry group (host:port) and fans the
     *  result out to every sibling variant sharing that entry. A TCP handshake
     *  RTT is a property of the entry address — decoy and lane variants of the
     *  same box share it exactly. Probing only the visible rows starved every
     *  hidden variant, so each representative flip (active-wins) stranded the
     *  row with no value at all. The sample also lands in the health journal,
     *  which doubles as the relay-pool evidence the rendezvous selection
     *  reads. */
    private suspend fun probeAllEntryGroups(endpoints: List<Endpoint>) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val groups = endpoints
            .filter { it.server.isNotBlank() && it.port in 1..65535 }
            .groupBy { it.server.lowercase() + ":" + it.port }
        coroutineScope {
            groups.entries.map { (key, group) ->
                async {
                    val rtt = endpointPingProber.probe(group.first())
                    val nowSec = System.currentTimeMillis() / 1000L
                    val window = endpointPingWindows[key].orEmpty().let { existing ->
                        if (rtt != null) {
                            existing + EndpointPingSample(nowSec, rtt)
                        } else {
                            existing
                        }
                    }
                    val trimmed = PingWindowPolicy.trimmed(window, nowSec)
                    endpointPingWindows[key] = trimmed
                    val minMs = trimmed.minOfOrNull { it.rttMs }?.toInt()
                    // A group whose samples all expired — persistent probe
                    // failure outliving the window — loses its value rather
                    // than displaying a stale one. Honest absence beats a
                    // number the path can no longer confirm.
                    endpointPings = if (minMs != null) {
                        endpointPings + group.associate { it.id to minMs }
                    } else {
                        endpointPings - group.map { it.id }.toSet()
                    }
                    if (rtt != null) {
                        healthRepository.recordPingSample(group.first().id, networkKey, rtt)
                    }
                }
            }.awaitAll()
        }
    }

    /** The in-memory ping map dies with the process, but the journal's samples
     *  are durable — seeding them back means rows render values within the
     *  first composition instead of staying blank until the first probe cycle
     *  completes. Only samples measured on the current network are reused. */
    /** Seeds the sliding windows — and through them the displayed values —
     *  from the journal's durable samples. Grouping mirrors the probe loop:
     *  variants of one host:port entry share the window exactly like they
     *  share fresh probe results, so lanes the journal knows only through
     *  their group's representative still render within the first
     *  composition. Only samples measured on the current network are reused. */
    private fun seedEndpointPingsFromJournal(endpoints: List<Endpoint>) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val nowSec = System.currentTimeMillis() / 1000L
        val samplesByEndpoint = healthStore.load()
            .filter { it.networkKey == networkKey }
            .associate { it.endpointId to it.pingSamples }
        if (samplesByEndpoint.isEmpty()) return
        endpoints
            .filter { it.server.isNotBlank() && it.port in 1..65535 }
            .groupBy { it.server.lowercase() + ":" + it.port }
            .forEach { (key, group) ->
                val trimmed = PingWindowPolicy.trimmed(
                    group.flatMap { samplesByEndpoint[it.id].orEmpty() },
                    nowSec,
                )
                if (trimmed.isEmpty()) return@forEach
                endpointPingWindows[key] = trimmed
                val minMs = trimmed.minOf { it.rttMs }.toInt()
                endpointPings = endpointPings + group.associate { it.id to minMs }
            }
    }

    private fun registerProviderBaselineNetworkCallback() {
        if (providerBaselineNetworkCallback != null) return
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleProviderBaselineNetworkRefresh()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                scheduleProviderBaselineNetworkRefresh()
            }

            override fun onLost(network: Network) {
                scheduleProviderBaselineNetworkRefresh()
            }
        }
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
            .onSuccess { providerBaselineNetworkCallback = callback }
    }

    private fun unregisterProviderBaselineNetworkCallback() {
        val callback = providerBaselineNetworkCallback ?: return
        providerBaselineNetworkCallback = null
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    private fun scheduleProviderBaselineNetworkRefresh() {
        mainHandler.post {
            if (providerBaselineNetworkCallback != null) maybeScheduleProviderBaseline()
        }
    }

    /** Measures a small direct-network baseline only while the tunnel is down.
     *  The probe is rate-limited per physical network, skipped on roaming and
     *  discarded if a VPN appears before it completes. Starting our tunnel or
     *  leaving the foreground cancels it so the measurement tail cannot be
     *  attributed incorrectly or continue as unattended background traffic. */
    private fun maybeScheduleProviderBaseline() {
        providerBaselineController?.refresh()
    }

    private fun cancelProviderBaselineMeasurement() {
        providerBaselineController?.cancel()
    }

    /** Endpoints carrying the current network's display health (same merge the
     *  compose pass renders by), so the fastest-exit policy can step around
     *  rows the health journal currently considers down. */
    private fun healthMergedEndpoints(endpoints: List<Endpoint>): List<Endpoint> {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val byEndpoint = healthRecords
            .filter { it.networkKey == networkKey }
            .associateBy { it.endpointId }
        return endpoints.map { endpoint ->
            val health = byEndpoint[endpoint.id]?.displayHealth(10) ?: return@map endpoint
            endpoint.copy(health = health)
        }
    }

    /** Journal end-to-end latencies for the current network, keyed by the
     *  endpoint that actually carried each tunnel. Relay lanes have no other
     *  honest latency evidence — their handshake ping covers only the visible
     *  first leg — so the automatic exit selection compares them by this
     *  windowed minimum of through-tunnel verification measurements. */
    private fun endToEndLatencies(): Map<String, Int> {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val nowSec = System.currentTimeMillis() / 1000L
        return healthRecords
            .filter { it.networkKey == networkKey }
            .mapNotNull { record ->
                EndToEndLatencyPolicy.windowedMinMs(record, nowSec)
                    ?.let { record.endpointId to it.toInt() }
            }
            .toMap()
    }

    private fun selectedEndpoint(): Endpoint? {
        val current = subscription ?: return null
        if (current.selectedEndpointId == TransportFailoverPolicy.AutomaticFastestEuEndpointId) {
            TransportFailoverPolicy.fastestEuropeanExit(
                endpoints = healthMergedEndpoints(current.endpoints),
                activeEndpointId = snapshot.endpointId.takeIf { snapshot.phase.isTunnelActive() },
                latencyByEndpointId = endpointPings,
                endToEndLatencyByEndpointId = endToEndLatencies(),
            )?.let { return it }
        }
        val plan = TransportFailoverPolicy.plan(
            endpoints = current.endpoints,
            preferredEndpointId = current.selectedEndpointId,
            currentEndpointId = snapshot.endpointId.takeIf { snapshot.phase.isTunnelActive() },
        )
        return plan.endpoints.firstOrNull { it.id == plan.preferredEndpointId }
            ?: plan.endpoints.firstOrNull()
    }

    private fun selectEndpoint(
        endpointId: String,
        invalidateSpeedTest: Boolean = true,
        userInitiated: Boolean = false,
    ) {
        if (invalidateSpeedTest) cancelSpeedTestMeasurement()
        val current = subscription
        val resolvedEndpointId = if (endpointId == TransportFailoverPolicy.AutomaticFastestEuEndpointId && current != null) {
            TransportFailoverPolicy.fastestEuropeanExit(
                endpoints = healthMergedEndpoints(current.endpoints),
                activeEndpointId = snapshot.endpointId.takeIf { snapshot.phase.isTunnelActive() },
                latencyByEndpointId = endpointPings,
                endToEndLatencyByEndpointId = endToEndLatencies(),
            )?.id
        } else {
            endpointId
        }
        val restartTunnel = snapshot.phase.isTunnelActive() &&
            resolvedEndpointId != null &&
            snapshot.endpointId != resolvedEndpointId &&
            !sameLogicalExit(snapshot.endpointId, resolvedEndpointId)
        subscription = repository.selectEndpoint(endpointId)
        if (endpointId != TransportFailoverPolicy.AutomaticFastestEuEndpointId) {
            settingsStore.recordEndpointUse(endpointId)
            endpointUsageVersion++
        }
        errorMessage = null
        if (restartTunnel) {
            connectTunnel()
        } else if (userInitiated && !snapshot.phase.isTunnelActive()) {
            // A deliberate tap on an endpoint is connect intent: in Error/Idle
            // nothing restarts the tunnel by itself, so the tap must mirror the
            // hero button's disclosure/consent flow instead of only storing the
            // selection. Internal restore paths never pass userInitiated.
            if (!vpnDisclosureAccepted()) {
                showVpnDisclosure = true
            } else {
                beginVpnConsent()
            }
        }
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



    /** The local mirror is the routing authority on this device. Account sync
     * only reconciles into/out of it; the tunnel never branches on subscription
     * metadata directly. Null exclusion atoms mean the legacy server/catalog
     * behavior still applies for installations that never edited the list. */
    private fun effectiveSplitTunnelDomains(mode: SplitTunnelMode = settingsState.splitTunnelDomainsMode): List<String> {
        if (mode == SplitTunnelMode.Include) return settingsState.splitTunnelIncludeDomainAtoms.orEmpty()
        settingsState.splitTunnelExcludeDomainAtoms?.let { return it }
        val current = subscription
        return CountryBypassPresets.effectiveDomainBypass(
            current?.bypassDomains.orEmpty(),
            networkCountryIso,
            settingsState.domainBypassEnabled,
            current?.bypassV2,
        )
    }

    /** Presentation-only rendering of a bypass atom: bare atoms gain the
     * wildcard prefix users recognize from other software, punycode segments
     * decode to their unicode zone. The tunnel compiler keeps consuming the
     * untouched atoms — this transform exists exclusively for the rules dialog. */
    private fun displayableBypassAtom(atom: String): String {
        if (atom.contains(":")) {
            return atom // domain:/geoip:-prefixed atoms are already explicit notation
        }
        val decoded = runCatching { java.net.IDN.toUnicode(atom) }.getOrDefault(atom)
        return "*.$decoded"
    }

    /** Inverse of [displayableBypassAtom] for edit callbacks: the inline list
     * renders decorated atoms, removals must strip the wildcard prefix and
     * re-encode unicode zones to the stored punycode form. */
    private fun rawBypassAtom(display: String): String {
        if (display.contains(":")) return display
        val bare = display.removePrefix("*.")
        return runCatching { java.net.IDN.toASCII(bare) }.getOrDefault(bare)
    }

    private fun localSplitTunnelState(): SplitTunnelV3 = SplitTunnelV3(
        version = 1,
        // The legacy account-wide mode mirrors the domains contour: pre-split
        // clients cannot express per-entity modes at all, and the domain side
        // carries the anti-blocking behavior their safety depends on.
        mode = settingsStore.splitTunnelDomainsMode(),
        updatedAtEpochMs = settingsStore.splitTunnelLocalUpdatedAt(),
        excludeDomains = settingsStore.splitTunnelExcludeDomainAtoms(),
        includeDomains = settingsStore.splitTunnelIncludeDomainAtoms(),
        excludeApps = settingsStore.splitTunnelExclusions().sorted(),
        includeApps = settingsStore.splitTunnelInclusions().sorted(),
        appMode = settingsStore.splitTunnelAppsMode(),
        domainMode = settingsStore.splitTunnelDomainsMode(),
    )

    private fun sameSplitTunnelContent(first: SplitTunnelV3, second: SplitTunnelV3): Boolean =
        first.mode == second.mode &&
            first.effectiveAppMode == second.effectiveAppMode &&
            first.effectiveDomainMode == second.effectiveDomainMode &&
            first.excludeDomains == second.excludeDomains &&
            first.includeDomains == second.includeDomains &&
            first.excludeApps.toSet() == second.excludeApps.toSet() &&
            first.includeApps.toSet() == second.includeApps.toSet()

    /** Staged contour configuration of the redesigned split tunneling screen.
     * Edits never write the routing authority (the prefs store) directly:
     * they accumulate here so a multi-tap editing session restarts the tunnel
     * once, when the user confirms with the apply banner or leaves the
     * screen. A null draft means no staged session. */
    data class SplitTunnelDraft(
        val appsEnabled: Boolean,
        val appsMode: SplitTunnelMode,
        val domainsEnabled: Boolean,
        val domainsMode: SplitTunnelMode,
        val exclusions: Set<String>,
        val inclusions: Set<String>,
        val excludeDomainAtoms: List<String>?,
        val includeDomainAtoms: List<String>?,
        val countryPresetEnabled: Boolean,
        val domainBypassEnabled: Boolean,
    )

    private fun splitTunnelSnapshot() = SplitTunnelDraft(
        appsEnabled = settingsStore.splitTunnelAppsEnabled(),
        appsMode = settingsStore.splitTunnelAppsMode(),
        domainsEnabled = settingsStore.splitTunnelDomainsEnabled(),
        domainsMode = settingsStore.splitTunnelDomainsMode(),
        exclusions = settingsStore.splitTunnelExclusions(),
        inclusions = settingsStore.splitTunnelInclusions(),
        excludeDomainAtoms = settingsStore.splitTunnelExcludeDomainAtoms(),
        includeDomainAtoms = settingsStore.splitTunnelIncludeDomainAtoms(),
        countryPresetEnabled = settingsStore.countryPresetEnabled(),
        domainBypassEnabled = settingsStore.domainBypassEnabled(),
    )

    private fun splitTunnelEditing(): SplitTunnelDraft = splitTunnelDraft ?: splitTunnelSnapshot()

    private fun updateSplitTunnelDraft(transform: (SplitTunnelDraft) -> SplitTunnelDraft) {
        splitTunnelDraft = transform(splitTunnelEditing())
    }

    private fun splitTunnelApplyPendingNow(): Boolean =
        splitTunnelDraft != null && splitTunnelDraft != splitTunnelSnapshot()

    /** The staged write: one transactional store update, so the service's
     * debounced rebuild restarts the tunnel exactly once per apply. Sync
     * uploads ride the usual trailing debounce afterwards. */
    private fun applySplitTunnelDraft() {
        val draft = splitTunnelDraft ?: return
        val appsInvalid = draft.appsEnabled &&
            draft.appsMode == SplitTunnelMode.Include && draft.inclusions.isEmpty()
        val domainsInvalid = draft.domainsEnabled &&
            draft.domainsMode == SplitTunnelMode.Include && draft.includeDomainAtoms.orEmpty().isEmpty()
        if (draft != splitTunnelSnapshot() && (appsInvalid || domainsInvalid)) {
            Toast.makeText(this, R.string.split_tunnel_include_required, Toast.LENGTH_LONG).show()
            return
        }
        if (draft != splitTunnelSnapshot()) {
            settingsStore.writeSplitTunnelContourState(
                appsEnabled = draft.appsEnabled,
                appsMode = draft.appsMode,
                domainsEnabled = draft.domainsEnabled,
                domainsMode = draft.domainsMode,
                exclusions = draft.exclusions,
                inclusions = draft.inclusions,
                excludeDomainAtoms = draft.excludeDomainAtoms,
                includeDomainAtoms = draft.includeDomainAtoms,
                countryPresetEnabled = draft.countryPresetEnabled,
                domainBypassEnabled = draft.domainBypassEnabled,
            )
        }
        splitTunnelDraft = null
        refreshSplitTunnelSettingsState()
        scheduleSplitTunnelUpload()
    }

    // ---- Split tunneling draft mutations (redesigned contour screen) ----

    private fun draftSetAppsEnabled(enabled: Boolean) =
        updateSplitTunnelDraft { it.copy(appsEnabled = enabled) }

    private fun draftSetDomainsEnabled(enabled: Boolean) =
        updateSplitTunnelDraft { it.copy(domainsEnabled = enabled) }

    private fun draftSetAppsMode(mode: SplitTunnelMode) =
        updateSplitTunnelDraft { it.copy(appsMode = mode) }

    private fun draftSetDomainsMode(mode: SplitTunnelMode) =
        updateSplitTunnelDraft { it.copy(domainsMode = mode) }

    private fun draftToggleApp(mode: SplitTunnelMode, packageName: String, selected: Boolean) =
        updateSplitTunnelDraft { draft ->
            when (mode) {
                SplitTunnelMode.Exclude -> draft.copy(
                    exclusions = if (selected) draft.exclusions + packageName else draft.exclusions - packageName,
                )
                SplitTunnelMode.Include -> draft.copy(
                    inclusions = if (selected) draft.inclusions + packageName else draft.inclusions - packageName,
                )
            }
        }

    /** The apps preset unions its catalog packages into the draft exclusions
     * exactly like the legacy immediate write did; unchecking subtracts them
     * again, and a hand-toggled overlap stays wherever the user put it. */
    private fun draftSetCountryPreset(enabled: Boolean) {
        val packages = CountryBypassPresets.catalogFor(networkCountryIso).orEmpty()
        updateSplitTunnelDraft { draft ->
            draft.copy(
                countryPresetEnabled = enabled,
                appsEnabled = enabled || draft.appsEnabled,
                exclusions = if (enabled) draft.exclusions + packages else draft.exclusions - packages,
            )
        }
    }

    /** The domains preset is subtractive over the effective list: checking
     * unions the region catalog into the manual atoms (materializing a
     * catalog-only null list first), unchecking subtracts the catalog again.
     * Nothing silently disappears either direction because the user sees the
     * materialized rows in the inline list. */
    /** The domain preset is a pure gate over automatic catalog atoms — never
     * an import. Flipping it rewrites nothing: while the manual list stays
     * null the effective set simply gains or loses the catalog contribution,
     * and a materialized manual list already overrides the catalog either
     * way. List edits materialize through the add/remove paths instead. */
    private fun draftSetDomainBypass(enabled: Boolean) {
        updateSplitTunnelDraft { draft -> draft.copy(domainBypassEnabled = enabled) }
    }

    private val splitTunnelAtomPattern = Regex("(domain:|geosite:|geoip:|full:|keyword:)?[a-z0-9*_.-]+")

    private fun validSplitTunnelAtoms(atoms: List<String>): Boolean =
        atoms.size <= 100 && atoms.all { it.length <= 120 && splitTunnelAtomPattern.matches(it) }

    /** Bulk paste editor save — the window the owner asked to keep alongside
     * the inline list. Validates exactly like the legacy save did; the atoms
     * land in the draft and apply with everything else. */
    private fun draftSaveDomainRules(mode: SplitTunnelMode, raw: String): Boolean {
        val atoms = normalizeBypassInput(raw)
        if (!validSplitTunnelAtoms(atoms)) {
            domainBypassSaveError = true
            return false
        }
        domainBypassSaveError = false
        updateSplitTunnelDraft { draft ->
            if (mode == SplitTunnelMode.Include) {
                draft.copy(includeDomainAtoms = atoms)
            } else {
                draft.copy(excludeDomainAtoms = atoms)
            }
        }
        return true
    }

    /** Inline single-atom add of the redesigned domain list. The first manual
     * edit on a catalog-only (null) exclusion list materializes the catalog
     * into the manual atoms so adding one row never silently drops the
     * region's anti-blocking bypass. */
    private fun draftAddDomainAtom(raw: String): Boolean {
        val atoms = normalizeBypassInput(raw)
        if (atoms.size != 1 || !validSplitTunnelAtoms(atoms)) {
            domainBypassSaveError = true
            return false
        }
        val atom = atoms.first()
        domainBypassSaveError = false
        updateSplitTunnelDraft { draft ->
            if (draft.domainsMode == SplitTunnelMode.Include) {
                val current = draft.includeDomainAtoms.orEmpty()
                if (atom in current) draft else draft.copy(includeDomainAtoms = listOf(atom) + current)
            } else {
                val current = draft.excludeDomainAtoms ?: effectiveSplitTunnelDomains(SplitTunnelMode.Exclude)
                if (atom in current) {
                    draft.copy(excludeDomainAtoms = current)
                } else {
                    draft.copy(excludeDomainAtoms = listOf(atom) + current)
                }
            }
        }
        return true
    }

    private fun draftRemoveDomainAtom(displayAtom: String) {
        val atom = rawBypassAtom(displayAtom)
        updateSplitTunnelDraft { draft ->
            if (draft.domainsMode == SplitTunnelMode.Include) {
                draft.copy(includeDomainAtoms = draft.includeDomainAtoms.orEmpty() - atom)
            } else {
                val current = draft.excludeDomainAtoms ?: effectiveSplitTunnelDomains(SplitTunnelMode.Exclude)
                draft.copy(excludeDomainAtoms = current - atom)
            }
        }
    }

    private fun refreshSplitTunnelSettingsState() {
        settingsState = settingsState.copy(
            splitTunnelEnabled = settingsStore.splitTunnelEnabled(),
            splitTunnelMode = settingsStore.splitTunnelMode(),
            splitTunnelAppsEnabled = settingsStore.splitTunnelAppsEnabled(),
            splitTunnelAppsMode = settingsStore.splitTunnelAppsMode(),
            splitTunnelDomainsEnabled = settingsStore.splitTunnelDomainsEnabled(),
            splitTunnelDomainsMode = settingsStore.splitTunnelDomainsMode(),
            splitTunnelExclusions = settingsStore.splitTunnelExclusions(),
            splitTunnelInclusions = settingsStore.splitTunnelInclusions(),
            splitTunnelExcludeDomainAtoms = settingsStore.splitTunnelExcludeDomainAtoms(),
            splitTunnelIncludeDomainAtoms = settingsStore.splitTunnelIncludeDomainAtoms(),
            splitTunnelSyncEnabled = settingsStore.splitTunnelSyncEnabled(),
        )
        updatePendingSplitTunnelRoute()
    }

    /** The xray compiler input of the domains contour. The compiler still
     * takes a single mode: exclusion atoms compile direction overrides,
     * inclusion mode adds the terminal direct catch-all. A disabled contour
     * compiles no domain rules at all, and inclusion with an empty list can
     * never compile either — the catch-all would turn the whole tunnel into
     * a pass-through, so the contour degrades to no rules instead. */
    private fun splitTunnelDomainCompileInput(): Pair<List<String>, SplitTunnelMode> {
        val domainsEnabled = settingsState.splitTunnelDomainsEnabled
        val domainsMode = settingsState.splitTunnelDomainsMode
        val atoms = if (domainsEnabled) effectiveSplitTunnelDomains(domainsMode) else emptyList()
        val noOp = !domainsEnabled || (domainsMode == SplitTunnelMode.Include && atoms.isEmpty())
        return (if (noOp) emptyList() else atoms) to (if (noOp) SplitTunnelMode.Exclude else domainsMode)
    }

    private fun updatePendingSplitTunnelRoute() {
        val current = TunnelRuntime.pendingStart ?: TunnelRuntime.activeStart ?: return
        val (atoms, mode) = splitTunnelDomainCompileInput()
        TunnelRuntime.pendingStart = current.copy(
            bypassDomains = atoms,
            splitTunnelMode = mode,
        )
    }

    private fun hasLocalSplitTunnelSetup(): Boolean =
        settingsStore.splitTunnelLocalUpdatedAt() > 0L ||
            settingsStore.splitTunnelMode() == SplitTunnelMode.Include ||
            settingsStore.splitTunnelExclusions().isNotEmpty() ||
            settingsStore.splitTunnelInclusions().isNotEmpty() ||
            settingsStore.splitTunnelExcludeDomainAtoms() != null ||
            settingsStore.splitTunnelIncludeDomainAtoms() != null




    /** User edits upload in a trailing debounce: app-picker multi-select must
     * not turn into one whole-state write per tap. */
    private fun scheduleSplitTunnelUpload() {
        if (!settingsStore.splitTunnelSyncEnabled() || !authSignedIn) return
        splitTunnelUploadJob?.cancel()
        splitTunnelUploadJob = scope.launch {
            delay(900L)
            uploadLocalSplitTunnelState(syncEnabled = true)
        }
    }

    private suspend fun uploadLocalSplitTunnelState(syncEnabled: Boolean): Boolean {
        val local = localSplitTunnelState()
        if (local.mode == SplitTunnelMode.Include && local.includeDomains.isNullOrEmpty() && local.includeApps.isEmpty()) {
            splitTunnelSyncError = true
            return false
        }
        val written = withContext(Dispatchers.IO) {
            authClient.writeSplitTunnel(local, syncEnabled)
        } ?: run {
            splitTunnelSyncError = true
            return false
        }
        if (settingsStore.splitTunnelLocalUpdatedAt() == local.updatedAtEpochMs) {
            settingsStore.applySyncedSplitTunnelState(written.asV3(), syncEnabled = written.syncEnabled)
            refreshSplitTunnelSettingsState()
        }
        splitTunnelSyncError = false
        return true
    }

    private fun applyRemoteSplitTunnelState(remote: VpnAuthClient.SplitTunnelAccountState) {
        splitTunnelDraft = null
        settingsStore.applySyncedSplitTunnelState(remote.asV3(), syncEnabled = remote.syncEnabled)
        splitTunnelSyncError = false
        refreshSplitTunnelSettingsState()
    }

    /** Initial opt-in is the only interactive conflict point. Afterwards the
     * account contract is deliberately last-write-wins and reconciliation is
     * automatic; asking on every subscription refresh would make multi-device
     * use impossible. */
    private fun setSplitTunnelSyncEnabled(enabled: Boolean) {
        if (splitTunnelSyncBusy) return
        if (!enabled) {
            settingsStore.setSplitTunnelSyncEnabled(false)
            refreshSplitTunnelSettingsState()
            scope.launch { uploadLocalSplitTunnelState(syncEnabled = false) }
            return
        }
        if (!authSignedIn) {
            splitTunnelSyncError = true
            return
        }
        splitTunnelSyncBusy = true
        splitTunnelSyncError = false
        scope.launch {
            val remote = withContext(Dispatchers.IO) { authClient.splitTunnel() }
            if (remote == null) {
                splitTunnelSyncError = true
            } else {
                val local = localSplitTunnelState()
                val remoteV3 = remote.asV3()
                when {
                    remote.updatedAtEpochMs <= 0L -> {
                        uploadLocalSplitTunnelState(syncEnabled = true)
                    }
                    !hasLocalSplitTunnelSetup() || sameSplitTunnelContent(local, remoteV3) -> {
                        applyRemoteSplitTunnelState(remote.copy(syncEnabled = true))
                        if (!remote.syncEnabled) uploadLocalSplitTunnelState(syncEnabled = true)
                    }
                    else -> splitTunnelConflictState = remote
                }
            }
            splitTunnelSyncBusy = false
        }
    }

    private fun resolveSplitTunnelConflict(download: Boolean) {
        val remote = splitTunnelConflictState ?: return
        splitTunnelConflictState = null
        splitTunnelSyncBusy = true
        scope.launch {
            if (download) {
                applyRemoteSplitTunnelState(remote.copy(syncEnabled = true))
                if (!remote.syncEnabled) uploadLocalSplitTunnelState(syncEnabled = true)
            } else {
                uploadLocalSplitTunnelState(syncEnabled = true)
            }
            splitTunnelSyncBusy = false
        }
    }

    /** Ordinary synchronization after opt-in. Local wall-clock edit times are
     * never compared with the server clock: a dirty local mirror uploads, and
     * otherwise an account revision different from the last synced one
     * downloads. If two dirty devices race, the later PUT is literally the
     * server-side last write and therefore wins. */
    private fun reconcileSplitTunnelSync() {
        if (!settingsStore.splitTunnelSyncEnabled() || !authSignedIn || splitTunnelSyncBusy) return
        scope.launch {
            val remote = withContext(Dispatchers.IO) { authClient.splitTunnel() }
                ?: subscription?.splitTunnel
                    ?.takeIf { it.updatedAtEpochMs > settingsStore.splitTunnelSyncedUpdatedAt() }
                    ?.let { parsed ->
                        VpnAuthClient.SplitTunnelAccountState(
                            mode = parsed.mode,
                            excludeDomains = parsed.excludeDomains,
                            includeDomains = parsed.includeDomains,
                            excludeApps = parsed.excludeApps,
                            includeApps = parsed.includeApps,
                            syncEnabled = true,
                            updatedAtEpochMs = parsed.updatedAtEpochMs,
                        )
                    }
            if (!settingsStore.splitTunnelSyncEnabled()) return@launch
            val dirty = settingsStore.splitTunnelLocalUpdatedAt() != settingsStore.splitTunnelSyncedUpdatedAt()
            when {
                dirty -> uploadLocalSplitTunnelState(syncEnabled = true)
                remote != null && remote.updatedAtEpochMs != settingsStore.splitTunnelSyncedUpdatedAt() ->
                    applyRemoteSplitTunnelState(remote)
            }
        }
    }

    /** Atoms of the domain preset for the detected network country. The v2
     * subscription catalog wins because the server owns catalog growth; the
     * bundled copy remains the pre-v2 fallback. */

    /** The server-owned manual bypass state, or null when the peer still rides
     * the automatic/default catalog. Pre-v2 subscriptions cannot represent a
     * deliberately cleared list distinctly, so an empty legacy list stays
     * non-manual here exactly as the legacy resolver treats it. */

    /** Converts user-facing wildcard/unicode domain text back into the xray atom
     * form the server validates. `*.ru` and `ru` are the same atom; Cyrillic
     * zones are encoded back to punycode before the PATCH. */
    private fun normalizeBypassAtomInput(entry: String): String {
        val withoutWildcard = entry.trim().removePrefix("*.")
        val prefixes = listOf("domain:", "geosite:", "geoip:", "full:", "keyword:")
        val prefix = prefixes.firstOrNull { withoutWildcard.startsWith(it) }.orEmpty()
        val value = withoutWildcard.removePrefix(prefix)
        val ascii = runCatching { java.net.IDN.toASCII(value) }.getOrDefault(value)
        return (prefix + ascii).lowercase()
    }

    private fun normalizeBypassInput(raw: String): List<String> =
        raw.lineSequence()
            .map { it.substringBefore('#') }
            .joinToString(" ")
            .split(Regex("""[,;\s]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map(::normalizeBypassAtomInput)




    /** Regional preset detection is deliberately multi-source: the network
     * country is empty on Wi-Fi-only devices, tablets and emulators, and the
     * preset boxes are part of the contour composition — they must not vanish
     * just because the first source is missing. The chain falls back to the
     * data SIM's home country and then to the device locale: for the anti-blocking
     * catalog use-case the locale is a closer approximation of the services
     * the user actually needs direct than no preset at all. */
    private fun refreshNetworkCountryIso() {
        networkCountryIso = runCatching {
            val identity = DataSubscriptionTelephony.forContext(applicationContext).currentIdentity()
            fun normalize(raw: String?): String? = raw?.trim()?.lowercase()?.takeIf { it.length == 2 }
            identity.networkCountryIso
                ?: identity.simCountryIso
                ?: normalize(java.util.Locale.getDefault().country)
        }.getOrNull()
    }

    /** Default-on contract of the app preset, symmetric to the domain bypass:
     * a user who never touched the checkbox gets the catalog of their network
     * country materialized once — bank and government apps working out of the
     * box is the anti-blocking baseline. An explicit choice in either direction
     * is final: the key exists, the materialization never fires. The write goes
     * through the same store path as the toggle, so the settings row, the app
     * picker and the privacy caption all show the change exactly as if the user
     * had flipped it themselves. */
    private fun maybeMaterializeCountryPreset() {
        if (settingsStore.hasCountryPresetChoice()) {
            return
        }
        val packages = CountryBypassPresets.catalogFor(networkCountryIso) ?: return
        settingsStore.setCountryPresetEnabled(true, packages)
        settingsState = settingsState.copy(
            countryPresetEnabled = true,
            splitTunnelEnabled = true,
            splitTunnelExclusions = settingsState.splitTunnelExclusions + packages,
        )
    }


    /** Unlike the app preset this is a pure preference: it never edits the
     *  exclusion set, it only gates the automatic per-country domain atoms.
     *  An active tunnel restarts because the effective routing rules change. */

    private fun setDnsFilterEnabled(enabled: Boolean) {
        if (!dnsFilteringAvailable) return
        settingsStore.setDnsFilterEnabled(enabled)
        settingsState = settingsState.copy(dnsFilterEnabled = enabled)
    }

    private fun setDnsFilterAdsTrackersEnabled(enabled: Boolean) {
        if (!dnsFilteringAvailable) return
        settingsStore.setDnsFilterAdsTrackersEnabled(enabled)
        settingsState = settingsState.copy(dnsFilterAdsTrackersEnabled = enabled)
    }

    private fun setDnsFilterThreatsEnabled(enabled: Boolean) {
        if (!dnsFilteringAvailable) return
        settingsStore.setDnsFilterThreatsEnabled(enabled)
        settingsState = settingsState.copy(dnsFilterThreatsEnabled = enabled)
    }

    private fun saveDnsFilterAllowlist(raw: String): Boolean {
        if (!dnsFilteringAvailable || dnsFilterAllowlistSaving) return false
        val tokens = raw.lineSequence()
            .map { it.substringBefore('#') }
            .joinToString(" ")
            .split(Regex("""[,;\s]+"""))
            .map { it.trim().removePrefix("*.").removeSuffix(".") }
            .filter { it.isNotEmpty() }
        val converted = tokens.map { atom -> runCatching { IDN.toASCII(atom).lowercase() }.getOrNull() }
        if (tokens.size > 100 || converted.any { it == null || invalidDnsAllowlistAtom(it) }) {
            dnsFilterAllowlistSaveError = true
            return false
        }
        val atoms = converted.filterNotNull().distinct()
        dnsFilterAllowlistSaving = true
        settingsStore.setDnsFilterAllowlist(atoms)
        dnsFilterAllowlistSaving = false
        dnsFilterAllowlistSaveError = false
        Toast.makeText(this, R.string.country_preset_save_success, Toast.LENGTH_SHORT).show()
        settingsState = settingsState.copy(dnsFilterAllowlist = atoms)
        return true
    }

    private fun invalidDnsAllowlistAtom(atom: String): Boolean {
        if (atom.isEmpty() || atom.length > 253) return true
        val labels = atom.split('.')
        return labels.any { label ->
            label.isEmpty() || label.length > 63 ||
                !label.first().isLetterOrDigit() || !label.last().isLetterOrDigit() ||
                label.any { character -> !character.isLetterOrDigit() && character != '-' }
        }
    }

    private fun setKillSwitchEnabled(enabled: Boolean) {
        settingsStore.setKillSwitchEnabled(enabled)
        settingsState = settingsState.copy(killSwitchEnabled = enabled)
    }

    private fun setNightSaverEnabled(enabled: Boolean) {
        settingsStore.setNightSaverEnabled(enabled)
        settingsState = settingsState.copy(nightSaverEnabled = enabled)
    }

    private fun setNightSaverWindow(startMinute: Int, endMinute: Int) {
        settingsStore.setNightSaverWindow(startMinute, endMinute)
        settingsState = settingsState.copy(
            nightSaverStartMinute = startMinute.coerceIn(0, 24 * 60 - 1),
            nightSaverEndMinute = endMinute.coerceIn(0, 24 * 60 - 1),
        )
    }

    private fun setNightSaverTrafficLimitEnabled(enabled: Boolean) {
        settingsStore.setNightSaverTrafficLimitEnabled(enabled)
        settingsState = settingsState.copy(nightSaverTrafficLimitEnabled = enabled)
    }

    private fun setNightSaverAppAllowed(packageName: String, allowed: Boolean) {
        settingsStore.setNightSaverAllowedApp(packageName, allowed)
        settingsState = settingsState.copy(
            nightSaverAllowedApps = if (allowed) {
                settingsState.nightSaverAllowedApps + packageName
            } else {
                settingsState.nightSaverAllowedApps - packageName
            },
        )
    }

    private fun openAccountDeletion() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://vpn.plexus.ing/delete-account")))
    }

    private fun setDiagnosticsVerboseEnabled(enabled: Boolean) {
        diagnosticLog.setVerboseEnabled(enabled)
        settingsState = settingsState.copy(diagnosticsVerboseEnabled = diagnosticLog.verboseEnabled)
    }

    /** The opt-in prompt exists because the settings toggle alone is
     *  effectively invisible: without an explicit ask almost nobody enables
     *  reporting and the public availability matrix never gathers evidence.
     *  Cadence decisions live in [AvailabilityPromptPolicy]; the show is
     *  recorded at decision time so a process death mid-dialog cannot
     *  double-count, and any explicit choice (this dialog's enable or the
     *  settings toggle) suppresses all future asks. */
    private fun maybeShowAvailabilityPrompt() {
        if (showAvailabilityPrompt) return
        val now = System.currentTimeMillis()
        val shouldShow = AvailabilityPromptPolicy.shouldShow(
            reportingEnabled = settingsStore.availabilityReportingEnabled(),
            userInteracted = settingsStore.availabilityReportingInteracted(),
            launchCount = settingsStore.appLaunchCount(),
            shownCount = settingsStore.availabilityPromptShownCount(),
            lastShownAtMs = settingsStore.availabilityPromptLastShownAtMs(),
            nowMs = now,
        )
        if (shouldShow) {
            settingsStore.recordAvailabilityPromptShown(now)
            showAvailabilityPrompt = true
        }
    }

    /** Availability reporting is strictly opt-in. Revoking consent also drops
     *  every queued measurement: data the user no longer agrees to share must
     *  never leave the device later. */
    private fun setAvailabilityReportingEnabled(enabled: Boolean) {
        settingsStore.setAvailabilityReportingEnabled(enabled)
        if (!enabled) {
            availabilityReporter().clearAll()
        }
        settingsState = settingsState.copy(availabilityReportingEnabled = enabled)
    }

    private fun setShowConnectionRoute(enabled: Boolean) {
        settingsStore.setShowConnectionRoute(enabled)
        settingsState = settingsState.copy(showConnectionRoute = enabled)
    }

    private fun availabilityReporter(): AvailabilityReporter =
        AvailabilityReporter(applicationContext, settingsStore, networkIdentityProvider)

    private fun setFeedbackText(value: String) {
        feedbackState = feedbackState.copy(
            text = value.take(FeedbackMaxUserChars),
            error = null,
        )
    }

    private fun setFeedbackAttachDiagnostics(enabled: Boolean) {
        feedbackState = feedbackState.copy(attachDiagnostics = enabled, error = null)
    }

    private fun pickFeedbackScreenshots() {
        if (!feedbackState.sending && feedbackState.screenshots.size < FeedbackMaxScreenshots) {
            feedbackScreenshotPicker.launch("image/*")
        }
    }

    private fun addFeedbackScreenshots(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val existing = feedbackState.screenshots.map { it.id }.toSet()
            val available = FeedbackMaxScreenshots - feedbackState.screenshots.size
            val additions = withContext(Dispatchers.IO) {
                uris.filter { it.toString() !in existing }.take(available).mapNotNull { uri ->
                    runCatching {
                        var name = "screenshot"
                        var size = 0L
                        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let {
                                    name = cursor.getString(it) ?: name
                                }
                                cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let {
                                    size = cursor.getLong(it)
                                }
                            }
                        }
                        val mime = contentResolver.getType(uri).orEmpty()
                        if (!mime.startsWith("image/") || size > FeedbackMaxScreenshotBytes) null else {
                            FeedbackScreenshotUiState(uri.toString(), name.substringAfterLast('/'), size, decodeFeedbackPreview(uri))
                        }
                    }.getOrNull()
                }
            }
            if (additions.isNotEmpty()) {
                feedbackState = feedbackState.copy(screenshots = feedbackState.screenshots + additions, error = null)
            }
        }
    }

    private fun decodeFeedbackPreview(uri: Uri): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        if (largest <= 0) return null
        var sample = 1
        while (largest / (sample * 2) >= 192) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
    }.getOrNull()

    private fun removeFeedbackScreenshot(id: String) {
        feedbackState = feedbackState.copy(
            screenshots = feedbackState.screenshots.filterNot { it.id == id },
            error = null,
        )
    }

    private fun sendFeedback() {
        val text = feedbackState.text.trim()
        if (text.isBlank() || feedbackState.sending) return
        if (!authSignedIn) {
            feedbackState = feedbackState.copy(error = FeedbackSendError.SignInRequired)
            return
        }
        val attachDiagnostics = feedbackState.attachDiagnostics
        feedbackState = feedbackState.copy(sending = true, sent = false, error = null)
        diagnosticLog.basic("feedback.submit.started", "diagnostics" to attachDiagnostics)
        scope.launch {
            val diagnostics = if (attachDiagnostics) {
                withContext(Dispatchers.IO) { diagnosticLog.exportBytes() }
            } else {
                null
            }
            if (attachDiagnostics && diagnostics == null) {
                diagnosticLog.basic("feedback.submit.failed", "stage" to "diagnostics")
                feedbackState = feedbackState.copy(sending = false, error = FeedbackSendError.Network)
                return@launch
            }
            val images = withContext(Dispatchers.IO) {
                feedbackState.screenshots.mapNotNull { screenshot ->
                    runCatching {
                        val uri = Uri.parse(screenshot.id)
                        val mime = contentResolver.getType(uri).orEmpty()
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        if (!mime.startsWith("image/") || bytes == null || bytes.isEmpty() || bytes.size > FeedbackMaxScreenshotBytes) {
                            null
                        } else {
                            FeedbackImagePart(screenshot.name, mime, bytes)
                        }
                    }.getOrNull()
                }
            }
            if (images.size != feedbackState.screenshots.size) {
                feedbackState = feedbackState.copy(sending = false, error = FeedbackSendError.Network)
                return@launch
            }
            val body = buildString {
                append(text)
                append("\n\n---\nPlexus VPN Android ")
                append(BuildConfig.VERSION_NAME)
                append(" (")
                append(BuildConfig.VERSION_CODE)
                append(")\nAndroid API ")
                append(Build.VERSION.SDK_INT)
            }
            val result = withContext(Dispatchers.IO) {
                authClient.submitFeedback(body, diagnostics, images)
            }
            authSignedIn = authClient.signedIn
            diagnosticLog.basic(
                "feedback.submit.finished",
                "result" to result.javaClass.simpleName,
                "diagnosticsBytes" to (diagnostics?.size ?: 0),
                "screenshots" to images.size,
            )
            feedbackState = when (result) {
                VpnAuthClient.FeedbackResult.Success -> feedbackState.copy(
                    text = "",
                    screenshots = emptyList(),
                    sending = false,
                    sent = true,
                    error = null,
                )
                VpnAuthClient.FeedbackResult.RateLimited -> feedbackState.copy(
                    sending = false,
                    error = FeedbackSendError.RateLimited,
                )
                VpnAuthClient.FeedbackResult.Unauthorized -> feedbackState.copy(
                    sending = false,
                    error = FeedbackSendError.SignInRequired,
                )
                VpnAuthClient.FeedbackResult.Failed -> feedbackState.copy(
                    sending = false,
                    error = FeedbackSendError.Network,
                )
            }
        }
    }

    private fun exportDiagnosticsLog() {
        if (diagnosticsExportInProgress) return
        diagnosticsExportInProgress = true
        scope.launch {
            val exportFile = withContext(Dispatchers.IO) {
                runCatching {
                    val directory = File(cacheDir, "diagnostic-export")
                    directory.listFiles()
                        ?.filter { it.isFile && it.name.startsWith("plexus-vpn-diagnostics-") }
                        ?.forEach { it.delete() }
                    val target = File(directory, "plexus-vpn-diagnostics-${System.currentTimeMillis()}.txt")
                    if (diagnosticLog.exportTo(target)) target else null
                }.getOrNull()
            }
            diagnosticsExportInProgress = false
            if (exportFile == null) {
                diagnosticLog.basic("diagnostics.export.failed", "stage" to "write")
                Toast.makeText(this@MainActivity, R.string.diagnostics_export_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            diagnosticLog.basic("diagnostics.export.created", "bytes" to exportFile.length())
            val opened = runCatching {
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    packageName + DiagnosticsProviderSuffix,
                    exportFile,
                )
                val shareTitle = getString(R.string.diagnostics_share_title)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, shareTitle)
                    clipData = ClipData.newUri(contentResolver, shareTitle, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(
                    Intent.createChooser(shareIntent, shareTitle).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                )
            }.isSuccess
            if (!opened) {
                diagnosticLog.basic("diagnostics.export.failed", "stage" to "share")
                Toast.makeText(this@MainActivity, R.string.diagnostics_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openSystemVpnSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
    }

    /** Live lockdown state is only answerable while the VPN service runs; between
     *  sessions the UI falls back to the last value the service observed. The
     *  secure-settings enrollment record would stay correct even with the
     *  service dead, but the platform marks always_on_vpn_app as not readable
     *  for regular apps, so the live-service sample plus its persisted copy is
     *  the ceiling the platform allows here. */
    private fun currentHardLockdownState(): Boolean? =
        TunnelStateBus.hardLockdownEnabled ?: settingsStore.lastKnownHardLockdown()

    /** Same live-or-cached shape as the lockdown state: the system only answers
     *  isAlwaysOn() on a running service, so between sessions the UI falls back
     *  to the last value the service persisted. */
    private fun currentAlwaysOnState(): Boolean? =
        TunnelStateBus.alwaysOnEnabled ?: settingsStore.lastKnownAlwaysOn()

    private fun refreshAlwaysOnHint() {
        alwaysOnHintVisible = AlwaysOnHintPlanner.shouldShow(
            alwaysOnEnabled = currentAlwaysOnState(),
            sessionWasConnected = settingsStore.vpnSessionWasConnected(),
            dismissCount = settingsStore.alwaysOnHintDismissCount(),
            lastDismissAtEpochMs = settingsStore.alwaysOnHintLastDismissAt(),
            nowEpochMs = System.currentTimeMillis(),
        )
    }

    /** Both paths that remove the hint — the explicit close and the click-through
     *  into the enrollment page — count as the bounded interactions the planner
     *  allows; actually enabling always-on retires the hint regardless. */
    private fun noteAlwaysOnHintInteraction() {
        settingsStore.noteAlwaysOnHintDismissed(System.currentTimeMillis())
        refreshAlwaysOnHint()
    }

    private fun refreshBatteryOptimizationState() {
        batteryOptimizationExempt = runCatching {
            val powerManager = getSystemService(PowerManager::class.java)
            powerManager?.isIgnoringBatteryOptimizations(packageName)
        }.getOrNull()
    }

    private fun openBatteryOptimizationSettings() {
        val request = runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                ),
            )
        }.isSuccess
        if (!request) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun initializeAppUpdates() {
        scope.launch {
            val stored = withContext(Dispatchers.IO) { updateController.storedDownload() }
            if (stored != null && stored.versionCode > BuildConfig.VERSION_CODE) {
                currentAppUpdate = updateFromStored(stored)
                ensureUpdateDownloadService(stored)
                observeStoredUpdate(stored)
            } else {
                if (stored != null) {
                    withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
                }
                checkForAppUpdate()
            }
        }
    }

    private fun checkForAppUpdateManually() {
        if (!appUpdatesEnabled) return
        if (appUpdateJob?.isActive == true) {
            Toast.makeText(this, R.string.update_check_started, Toast.LENGTH_SHORT).show()
            return
        }
        checkForAppUpdate(force = true, notifyUser = true)
    }

    private fun checkForAppUpdate(force: Boolean = false, notifyUser: Boolean = false) {
        if (!appUpdatesEnabled || appUpdateJob?.isActive == true) return
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        updateController.discoveredUpdate(BuildConfig.VERSION_CODE, supportedAbis)?.let(::presentAvailableAppUpdate)
        val due = updateController.updateCheckDue(System.currentTimeMillis())
        diagnosticLog.verbose(
            "update.check.rate-limit",
            "source" to UpdateCheckSource.InApp.wireValue,
            "due" to due,
        )
        if (!force && !due) return
        if (notifyUser) {
            Toast.makeText(this, R.string.update_check_started, Toast.LENGTH_SHORT).show()
        }
        diagnosticLog.basic(
            "update.check.start",
            "source" to UpdateCheckSource.InApp.wireValue,
            "currentVersionCode" to BuildConfig.VERSION_CODE,
            "manual" to force,
        )
        appUpdateJob = scope.launch {
            val startedAtMs = System.currentTimeMillis()
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    updateController.checkForUpdate(
                        currentVersionCode = BuildConfig.VERSION_CODE,
                        supportedAbis = supportedAbis,
                        diagnosticLog = diagnosticLog,
                        source = UpdateCheckSource.InApp,
                    )
                }
            }
            updateController.noteUpdateCheckAttempt(System.currentTimeMillis(), outcome.isSuccess)
            val update = outcome.getOrNull()
            val failure = outcome.exceptionOrNull()
            when {
                failure != null -> {
                    diagnosticLog.basic(
                        "update.check.failure",
                        "source" to UpdateCheckSource.InApp.wireValue,
                        "error" to failure,
                        "durationMs" to (System.currentTimeMillis() - startedAtMs),
                    )
                    if (notifyUser) Toast.makeText(this@MainActivity, R.string.update_check_failed, Toast.LENGTH_SHORT).show()
                }
                update != null -> {
                    presentAvailableAppUpdate(update)
                    if (notifyUser) appUpdateDialogVisible = true
                }
                else -> {
                    diagnosticLog.basic(
                        "update.check.finish",
                        "source" to UpdateCheckSource.InApp.wireValue,
                        "outcome" to "no-update",
                        "durationMs" to (System.currentTimeMillis() - startedAtMs),
                    )
                    if (notifyUser) Toast.makeText(this@MainActivity, R.string.update_check_no_update, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun presentAvailableAppUpdate(update: AppUpdateController.Update) {
        when (appUpdateState?.stage) {
            AppUpdateStage.Downloading,
            AppUpdateStage.Verifying,
            AppUpdateStage.ReadyToInstall,
            -> return
            else -> Unit
        }
        currentAppUpdate = update
        appUpdateState = AppUpdateUiState(
            version = update.version,
            stage = AppUpdateStage.Available,
            totalBytes = update.artifact.sizeBytes,
        )
    }

    private fun updateFromStored(stored: AppUpdateController.StoredDownload): AppUpdateController.Update =
        AppUpdateController.Update(
            version = stored.version,
            versionCode = stored.versionCode,
            abi = stored.abi,
            artifact = AppUpdateArtifact(stored.fileName, stored.sha256, stored.sizeBytes),
            downloadBaseUrl = stored.downloadBaseUrl,
        )

    private fun resumeAppUpdateObservation() {
        if (!appUpdatesEnabled || appUpdatePollJob?.isActive == true) return
        scope.launch {
            val stored = withContext(Dispatchers.IO) { updateController.storedDownload() }
            if (stored != null && stored.versionCode > BuildConfig.VERSION_CODE) {
                if (currentAppUpdate == null) currentAppUpdate = updateFromStored(stored)
                ensureUpdateDownloadService(stored)
                observeStoredUpdate(stored)
            }
        }
    }

    private fun ensureUpdateDownloadService(stored: AppUpdateController.StoredDownload) {
        when (stored.state) {
            AppUpdateController.DownloadStatus.Pending,
            AppUpdateController.DownloadStatus.Running,
            AppUpdateController.DownloadStatus.Paused,
            -> AppUpdateDownloadServiceLauncher.start(applicationContext, stored.downloadToken)
            else -> Unit
        }
    }

    private fun observeStoredUpdate(stored: AppUpdateController.StoredDownload) {
        appUpdatePollJob?.cancel()
        appUpdatePollJob = scope.launch {
            val stallDetector = ProgressStallDetector()
            while (isActive) {
                val download = withContext(Dispatchers.IO) { updateController.queryDownload(stored) }
                when (download.status) {
                    AppUpdateController.DownloadStatus.Pending,
                    AppUpdateController.DownloadStatus.Running,
                    AppUpdateController.DownloadStatus.Paused,
                    -> {
                        val total = stored.sizeBytes
                        appUpdateState = AppUpdateUiState(
                            version = stored.version,
                            stage = AppUpdateStage.Downloading,
                            downloadedBytes = download.downloadedBytes,
                            totalBytes = total,
                            progressText = updateProgressText(download.downloadedBytes, total),
                        )
                        val stallThreshold = if (download.status == AppUpdateController.DownloadStatus.Running) {
                            RunningUpdateStallThresholdMs
                        } else {
                            QueuedUpdateStallThresholdMs
                        }
                        if (stallDetector.isStalled(download.downloadedBytes, SystemClock.elapsedRealtime(), stallThreshold)) {
                            failStalledUpdateDownload(stored)
                            return@launch
                        }
                        delay(700)
                    }
                    AppUpdateController.DownloadStatus.Successful -> {
                        verifyStoredUpdate(stored)
                        return@launch
                    }
                    AppUpdateController.DownloadStatus.Failed,
                    AppUpdateController.DownloadStatus.Missing,
                    -> {
                        showUpdateFailure(stored)
                        return@launch
                    }
                }
            }
        }
    }

    private suspend fun cancelAndClearUpdateDownload() {
        val downloadToken = withContext(Dispatchers.IO) { updateController.storedDownload()?.downloadToken }
        val cancelDelivered = AppUpdateDownloadServiceLauncher.cancel(applicationContext, downloadToken)
        if (!cancelDelivered) {
            withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
            return
        }
        repeat(UpdateDownloadCancelWaitRounds) {
            val cleared = withContext(Dispatchers.IO) { updateController.storedDownload() == null }
            if (cleared) return
            delay(UpdateDownloadCancelPollMs)
        }
        withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
    }

    private suspend fun failStalledUpdateDownload(stored: AppUpdateController.StoredDownload) {
        cancelAndClearUpdateDownload()
        showUpdateFailure(stored)
    }

    private suspend fun verifyStoredUpdate(stored: AppUpdateController.StoredDownload) {
        appUpdateState = AppUpdateUiState(
            version = stored.version,
            stage = AppUpdateStage.Verifying,
            totalBytes = stored.sizeBytes,
        )
        val verified = withContext(Dispatchers.IO) {
            updateController.stagedInstall() != null ||
                updateController.targetFile(stored.fileName)?.let { file ->
                    updateController.stageVerifiedDownload(file, stored.sha256, stored.sizeBytes)
                } != null
        }
        if (verified) {
            appUpdateState = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
            )
        } else {
            withContext(Dispatchers.IO) {
                updateController.deleteDownloadFiles(stored)
            }
            showUpdateFailure(stored)
        }
    }

    private fun showUpdateFailure(stored: AppUpdateController.StoredDownload) {
        appUpdateState = AppUpdateUiState(
            version = stored.version,
            stage = AppUpdateStage.Failed,
            totalBytes = stored.sizeBytes,
        )
    }

    private fun onAppUpdatePrimaryClick() {
        when (appUpdateState?.stage) {
            AppUpdateStage.Available,
            AppUpdateStage.Failed,
            -> startAppUpdateDownload()
            AppUpdateStage.ReadyToInstall -> installAppUpdate()
            else -> Unit
        }
    }

    private fun startAppUpdateDownload() {
        val update = currentAppUpdate ?: return
        if (appUpdateState?.stage == AppUpdateStage.Downloading || appUpdateState?.stage == AppUpdateStage.Verifying) return
        appUpdatePollJob?.cancel()
        appUpdateState = AppUpdateUiState(
            version = update.version,
            stage = AppUpdateStage.Downloading,
            totalBytes = update.artifact.sizeBytes,
            progressText = updateProgressText(0, update.artifact.sizeBytes),
        )
        val artifactTunnelPhase = TunnelStateBus.lastSnapshot?.phase ?: snapshot.phase
        val preferTunnelLocalArtifactHost = artifactTunnelPhase == ConnectionPhase.Connected ||
            artifactTunnelPhase == ConnectionPhase.Degraded
        scope.launch {
            val stored = runCatching {
                withContext(Dispatchers.IO) {
                    updateController.prepareDownload(
                        update = update,
                        preferTunnelLocalArtifactHost = preferTunnelLocalArtifactHost,
                        diagnosticLog = diagnosticLog,
                    )
                }
            }.getOrNull()
            val serviceStarted = stored != null &&
                AppUpdateDownloadServiceLauncher.start(applicationContext, stored.downloadToken)
            if (stored == null || !serviceStarted) {
                if (stored != null) {
                    withContext(Dispatchers.IO) { updateController.clearStoredDownload() }
                }
                appUpdateState = AppUpdateUiState(
                    version = update.version,
                    stage = AppUpdateStage.Failed,
                    totalBytes = update.artifact.sizeBytes,
                )
            } else {
                observeStoredUpdate(stored)
            }
        }
    }

    private fun cancelAppUpdateDownload() {
        val state = appUpdateState ?: return
        if (state.stage != AppUpdateStage.Downloading) return
        appUpdatePollJob?.cancel()
        scope.launch {
            cancelAndClearUpdateDownload()
            appUpdateState = state.copy(
                stage = AppUpdateStage.Available,
                downloadedBytes = 0,
                progressText = null,
            )
        }
    }

    private fun installAppUpdate() {
        val stored = updateController.storedDownload() ?: return
        if (!updateController.canRequestPackageInstalls()) {
            appUpdateState = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
                installPermissionRequired = true,
            )
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            runCatching { updateInstallPermission.launch(intent) }
            return
        }
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                updateController.stagedInstall()
                    ?: updateController.targetFile(stored.fileName)?.let { candidate ->
                        updateController.stageVerifiedDownload(candidate, stored.sha256, stored.sizeBytes)
                    }
            }
            if (file == null) {
                showUpdateFailure(stored)
                return@launch
            }
            appUpdateState = AppUpdateUiState(
                version = stored.version,
                stage = AppUpdateStage.ReadyToInstall,
                totalBytes = stored.sizeBytes,
            )
            val launched = runCatching { startActivity(updateController.installIntent(file)) }.isSuccess
            if (!launched) showUpdateFailure(stored)
        }
    }

    private fun updateProgressText(downloadedBytes: Long, totalBytes: Long?): String =
        if (totalBytes != null && totalBytes > 0) {
            getString(R.string.update_downloading_progress, formatBytes(downloadedBytes), formatBytes(totalBytes))
        } else {
            getString(R.string.update_downloading_progress_unknown, formatBytes(downloadedBytes))
        }

    /** Replaces a divergent manual list with the current country preset after
     * the user confirms the overwrite warning. The preset is materialized as
     * the local exclusion list exactly like the former server-side overwrite;
     * later catalog growth then no longer applies implicitly. */

    private fun importSubscription(url: String) {
        if (importingSubscription) return
        importingSubscription = true
        subscriptionError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repository.importSubscription(url) }
            importingSubscription = false
            if (result.success) {
                val reconnectTunnel = snapshot.phase.isTunnelActive()
                subscription = result.snapshot
                provisionVkturnDevicePeer(result.snapshot)
                refreshError = null
                    dismissedRefreshError = null
                subscriptionError = null
                subscriptionEditorVisible = false
                if (reconnectTunnel) {
                    settingsVisible = false
                    settingsPage = SettingsPage.Home
                    connectTunnel()
                }
            } else {
                subscriptionError = result.error
            }
        }
    }

    private fun copySubscriptionUrlToClipboard() {
        // User-initiated export of the portable credential: the URL leaves the
        // encrypted store only into the system clipboard, never into logs,
        // files or composition state.
        val url = repository.current()?.subscriptionUrl ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("plexus-subscription", url))
        Toast.makeText(this, R.string.subscription_url_copied, Toast.LENGTH_SHORT).show()
    }

    private fun deleteSubscription() {
        VpnReliabilityController.markUserDisconnected(applicationContext)
        if (!repository.removeSubscription()) {
            subscriptionError = SubscriptionError.StorageUnavailable
            return
        }
        if (snapshot.phase.isTunnelActive()) {
            startService(Intent(this, PlexusVpnService::class.java).setAction(PlexusVpnService.ActionStop))
        }
        subscription = null
        subscriptionEditorVisible = false
        subscriptionError = null
        refreshError = null
                    dismissedRefreshError = null
        errorMessage = null
    }

    private fun startSubscriptionRefreshLoop() {
        if (subscriptionRefreshLoopJob?.isActive == true) return
        subscriptionRefreshLoopJob = scope.launch {
            while (isActive) {
                delay(SubscriptionRefreshCheckIntervalMs)
                refreshSubscriptionIfDue()
            }
        }
    }

    private fun refreshSubscriptionIfDue() {
        val installed = subscription ?: return
        if (installed.endpoints.isNotEmpty() && !repository.refreshDue(installed)) return
        if (refreshingSubscription) return
        val now = System.currentTimeMillis()
        val lastAttempt = settingsStore.automaticSubscriptionRefreshAttemptAt()
        val sinceLastAttempt = now - lastAttempt
        if (lastAttempt > 0L && sinceLastAttempt >= 0L && sinceLastAttempt < AutomaticSubscriptionRefreshRetryMs) return
        settingsStore.setAutomaticSubscriptionRefreshAttemptAt(now)
        refreshSubscription()
    }

    /** Throttle lane changes invalidate cached endpoint ports. A total tunnel
     * failure therefore refreshes the subscription immediately and then retries
     * with exponential backoff; a successful refresh reconnects the tunnel. */
    private fun refreshSubscriptionAfterTunnelFailure() {
        if (subscription == null || refreshingSubscription) return
        refreshingSubscription = true
        scope.launch {
            var backoffMs = if (nightSaverController.activeNow()) {
                NightTunnelFailureRefreshMinBackoffMs
            } else {
                TunnelFailureRefreshMinBackoffMs
            }
            while (isActive && subscription != null && snapshot.phase == ConnectionPhase.Error) {
                val result = withContext(Dispatchers.IO) { repository.refresh() }
                if (result.success) {
                    subscription = result.snapshot
                    provisionVkturnDevicePeer(result.snapshot)
                    refreshError = null
                    dismissedRefreshError = null
                    if (snapshot.phase == ConnectionPhase.Error) {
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
                    subscription = null
                    break
                }
                val sleepMs = if (nightSaverController.activeNow()) {
                    backoffMs.coerceAtLeast(NightTunnelFailureRefreshMinBackoffMs)
                } else {
                    backoffMs
                }
                // The backoff can reach tens of minutes, but the tunnel may
                // recover on its own in the meantime (the user connecting
                // another endpoint is the common case). Sleeping blind would
                // keep refreshingSubscription true — and the spinner turning —
                // long after the recovery, so the wait is sliced and the loop
                // condition re-evaluated every few seconds.
                var sleptMs = 0L
                while (sleptMs < sleepMs && isActive && subscription != null &&
                    snapshot.phase == ConnectionPhase.Error
                ) {
                    val sliceMs = (sleepMs - sleptMs).coerceAtMost(TunnelFailureRefreshPollSliceMs)
                    delay(sliceMs)
                    sleptMs += sliceMs
                }
                backoffMs = (backoffMs * 2).coerceAtMost(30 * 60_000L)
            }
            refreshingSubscription = false
        }
    }

    private fun refreshSubscription(notifyUser: Boolean = false) {
        if (refreshingSubscription) return
        refreshingSubscription = true
        scope.launch {
            val before = subscription
            val previousEffectiveDomains = effectiveSplitTunnelDomains()
            val result = withContext(Dispatchers.IO) { repository.refresh() }
            refreshingSubscription = false
            val refreshed = result.snapshot
            if (refreshed != null) subscription = refreshed
            val bypassChanged = refreshed != null && effectiveSplitTunnelDomains() != previousEffectiveDomains
            if (result.success) {
                provisionVkturnDevicePeer(refreshed)
                reconcileSplitTunnelSync()
            }
            // Network-class noise is surfaced only when the user asked for
            // the refresh themselves — background attempts (the daily cadence)
            // fail silently because there is nothing actionable in them.
            refreshError = result.error?.takeUnless {
                !notifyUser && isNetworkClassRefreshError(it)
            }
            if (result.error == SubscriptionError.NoSubscription) {
                subscription = null
            }
            if (notifyUser && result.success && refreshed != null) {
                val messageRes = if (sameSubscriptionContent(before, refreshed)) {
                    R.string.subscription_configs_current
                } else {
                    R.string.subscription_configs_updated
                }
                Toast.makeText(this@MainActivity, messageRes, Toast.LENGTH_SHORT).show()
            }
            if (bypassChanged && snapshot.phase.isTunnelActive()) {
                connectTunnel()
            }
        }
    }

    /** The vkturn device peer is minted eagerly after every successful
     *  subscription delivery, never first at failover time: the fallback
     *  exists for networks where a control-plane mint may already be
     *  impossible, while a subscription refresh by definition happened when
     *  connectivity still worked. Minting is idempotent and cheap; failure is
     *  silent and the next refresh retries. */
    private fun provisionVkturnDevicePeer(snapshot: SubscriptionSnapshot?) {
        if (snapshot?.vkturn == null || !VkturnRuntime.gocorePresent) return
        val subscriptionUrl = snapshot.subscriptionUrl
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                VkturnRuntime.devicePeerManager(applicationContext).ensureDevicePeer(subscriptionUrl)
            }.getOrNull()
            if (result?.success != true) {
                diagnosticLog.verbose("vkturn.peer.mint", "error" to result?.error)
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

    private fun toggleTunnel() {
        when (snapshot.phase) {
            ConnectionPhase.Connected,
            ConnectionPhase.Connecting,
            ConnectionPhase.Degraded,
            ConnectionPhase.Reconnecting,
            ConnectionPhase.Selecting,
            -> {
                cancelSpeedTestMeasurement()
                VpnReliabilityController.markUserDisconnected(applicationContext)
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

    /** Long-press on the settings version row reveals/hides the experimental
     *  section. The vkturn row itself only exists when the private harvester
     *  artifact is compiled into this build (VkTurnHarvesterProviders.present),
     *  so release builds never surface it at all. */
    private fun onVersionLongClick() {
        experimentalRevealed = !experimentalRevealed
        settingsStore.setExperimentalRevealed(experimentalRevealed)
        settingsState = settingsState.copy(experimentalRevealed = experimentalRevealed)
    }

    /** Revoking the consent is immediate; granting it always goes through
     *  the explicit risk-consent dialog first. The consent expires after the
     *  policy window and is then re-asked contextually at the next incident. */
    private fun onVkturnOptInClick() {
        if (vkturnOptIn) {
            vkturnOptIn = false
            settingsStore.revokeVkturnConsent()
        } else {
            vkturnConsentChecked = false
            vkturnConsentContextual = false
            showVkturnConsent = true
        }
    }

    /** The contextual entry into the risk-consent dialog: the tunnel service
     *  marked a total-failure incident in which the unconsented vkturn reserve
     *  was the only untried path. No-ops while a valid consent exists (the
     *  transport already engages silently) or no incident marker stands. */
    private fun maybeShowVkturnConsentPrompt() {
        if (showVkturnConsent) return
        val now = System.currentTimeMillis()
        if (settingsStore.vkturnConsentValid(now)) return
        if (settingsStore.vkturnConsentPendingSinceMs() <= 0L) return
        vkturnConsentChecked = false
        vkturnConsentContextual = true
        showVkturnConsent = true
    }

    private fun onVkturnConsentConfirmed() {
        settingsStore.grantVkturnConsent(System.currentTimeMillis())
        vkturnOptIn = true
        ing.plexus.vpn.vkturn.VkturnConsentNotifier(applicationContext).cancel()
        val reconnect = vkturnConsentContextual && !snapshot.phase.isTunnelActive()
        showVkturnConsent = false
        vkturnConsentContextual = false
        if (reconnect) {
            // the consent exists to restore connectivity — leaving the user
            // at a dead tunnel after they accepted the reserve would be a lie
            beginVpnConsent()
        }
    }

    private fun onVkturnConsentDeclined() {
        settingsStore.markVkturnConsentDeclined(System.currentTimeMillis())
        vkturnOptIn = false
        ing.plexus.vpn.vkturn.VkturnConsentNotifier(applicationContext).cancel()
        showVkturnConsent = false
        vkturnConsentContextual = false
    }

    private fun pauseTunnel(untilEpochMs: Long) {
        cancelSpeedTestMeasurement()
        VpnReliabilityController.markPaused(applicationContext, untilEpochMs)
        pausedUntilEpochMs = untilEpochMs
        startService(
            Intent(this, PlexusVpnService::class.java)
                .setAction(PlexusVpnService.ActionStop)
                .putExtra(PlexusVpnService.ExtraMarkDesiredOff, false),
        )
    }

    private fun dismissVpnDisclosure() {
        showVpnDisclosure = false
        pendingSpeedTestEndpointId?.let { endpointId ->
            pendingSpeedTestEndpointId = null
            pendingSpeedTestObservedReconnect = false
            pendingSpeedTestRestore = null
            speedTestStates = speedTestStates + (endpointId to SpeedTestRowState.Failed)
        }
    }

    private fun beginVpnConsent() {
        // Connecting starts the foreground service whose status notification —
        // and later the update-available notification — is only visible when
        // the runtime notifications permission is granted. The connect moment
        // is the honest context for the ask: the user just expressed the intent
        // to run a persistent tunnel.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequest.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        pendingVpnConsentEphemeral = pendingSpeedTestEndpointId != null && !snapshot.phase.isTunnelActive()
        val consent = VpnService.prepare(this)
        if (consent == null) {
            connectTunnel(markUserIntent = !pendingVpnConsentEphemeral)
            pendingVpnConsentEphemeral = false
        } else {
            vpnConsent.launch(consent)
        }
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

    private fun connectTunnel(markUserIntent: Boolean = true) {
        val current = subscription
        val endpoint = selectedEndpoint()
        val usableEndpoints = current?.endpoints.orEmpty().filter { it.protocol != TransportProtocol.Unsupported }
        if (endpoint == null || endpoint.protocol == TransportProtocol.Unsupported || usableEndpoints.isEmpty()) {
            stateMachine.failed(endpoint?.id, TunnelErrorCodes.NoEndpoints)
            snapshot = stateMachine.snapshot
            errorMessage = connectErrorText(TunnelErrorCodes.NoEndpoints)
            return
        }
        cancelProviderBaselineMeasurement()
        if (markUserIntent) VpnReliabilityController.markConnectRequested(applicationContext)
        stateMachine.connecting(endpoint.id, endpoint.title)
        snapshot = stateMachine.snapshot
        errorMessage = null
        val (preferredEndpointId, orderedEndpoints) = debugEndpointInjection(endpoint, usableEndpoints)
        val (splitTunnelDomains, splitTunnelMode) = splitTunnelDomainCompileInput()
        TunnelRuntime.pendingStart = PendingTunnelStart(
            preferredEndpointId = preferredEndpointId,
            endpoints = orderedEndpoints,
            bypassDomains = splitTunnelDomains,
            splitTunnelMode = splitTunnelMode,
        )
        val intent = Intent(this@MainActivity, PlexusVpnService::class.java)
            .setAction(PlexusVpnService.ActionStart)
            .putExtra(PlexusVpnService.ExtraEphemeralTunnel, !markUserIntent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    /** Debug-only validation hook for control-plane failover proof. The file
     * carries only host:port for a synthetic unreachable endpoint; the real
     * endpoint supplies the confidential transport shape in memory and is never
     * written back to disk. Release builds ignore the hook completely. */
    private fun debugEndpointInjection(
        selected: Endpoint,
        usableEndpoints: List<Endpoint>,
    ): Pair<String, List<Endpoint>> {
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!debuggable) return selected.id to usableEndpoints
        val spec = runCatching {
            File(filesDir, DebugEndpointInjectionFile).takeIf { it.exists() }?.readText()?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return selected.id to usableEndpoints
        val host = spec.substringBeforeLast(':').takeIf { it.isNotBlank() } ?: return selected.id to usableEndpoints
        val port = spec.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
            ?: return selected.id to usableEndpoints
        val injected = selected.copy(
            id = "debug-unreachable-$host-$port",
            server = host,
            port = port,
            routeClass = EndpointRouteClass.MskRelay,
        )
        return injected.id to listOf(injected) + usableEndpoints
    }

    /** Errors whose only content is "the network did not cooperate". They are
     *  meaningful when the user explicitly asked for a refresh, but pure noise
     *  when raised by background machinery during a tunnel failure — the dead
     *  tunnel already communicates exactly the same fact. */
    private fun isNetworkClassRefreshError(error: SubscriptionError): Boolean = when (error) {
        SubscriptionError.NetworkUnavailable,
        SubscriptionError.SecureConnectionFailed,
        SubscriptionError.SubscriptionUnavailable,
        -> true
        else -> false
    }

    private fun refreshNoticeResource(error: SubscriptionError): Int = when (error) {
        SubscriptionError.NetworkUnavailable,
        SubscriptionError.SecureConnectionFailed,
        SubscriptionError.SubscriptionUnavailable,
        -> R.string.refresh_notice_connection
        else -> subscriptionErrorResource(error)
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

    private fun connectErrorText(code: String?, failureClass: ConnectFailureClass? = null): String = getString(
        when {
            code == TunnelErrorCodes.VpnConsentDenied -> R.string.error_vpn_consent
            code == TunnelErrorCodes.NoEndpoints -> R.string.error_no_endpoints
            failureClass == ConnectFailureClass.ConnectRefused -> R.string.error_endpoint_refused
            failureClass == ConnectFailureClass.ConnectTimeout -> R.string.error_endpoint_timeout
            failureClass == ConnectFailureClass.NetworkUnreachable -> R.string.error_endpoint_unreachable
            failureClass == ConnectFailureClass.TlsHandshake -> R.string.error_tls_handshake
            failureClass == ConnectFailureClass.EngineCrash -> R.string.error_engine_start
            failureClass == ConnectFailureClass.TunnelVerification -> R.string.error_traffic_check
            code == TunnelErrorCodes.EndpointConfigInvalid || code == TunnelErrorCodes.MissingClientConfig -> R.string.error_endpoint_config
            code == TunnelErrorCodes.VpnEstablishFailed -> R.string.error_vpn_establish
            code == TunnelErrorCodes.EngineStartFailed -> R.string.error_engine_start
            code == TunnelErrorCodes.TrafficCheckFailed -> R.string.error_traffic_check
            else -> R.string.error_unexpected
        },
    )

    private fun syncSessionStatsTicker() {
        mainHandler.removeCallbacks(sessionStatsTickRunnable)
        sessionMetricsPollJob?.cancel()
        sessionMetricsPollJob = null
        val baseline = sessionStatsBaseline
        if (activityResumed && baseline != null) {
            mainHandler.postDelayed(sessionStatsTickRunnable, SessionStatsTickIntervalMs)
            val metricsPort = baseline.metricsPort
            if (metricsPort != null) {
                sessionMetricsPollJob = scope.launch {
                    while (isActive) {
                        val counters = withContext(Dispatchers.IO) {
                            XrayOutboundMetrics.fetch(metricsPort)
                        }
                        if (!isActive || sessionStatsBaseline != baseline) break
                        if (counters != null) {
                            sessionProxyCounters = counters
                            sessionProxyCountersBaseline = baseline
                            updateSessionStats()
                        }
                        delay(SessionStatsTickIntervalMs)
                    }
                }
            }
        }
    }

    private fun updateSessionStats() {
        val baseline = sessionStatsBaseline
        if (baseline == null || !snapshot.phase.isTunnelActive()) {
            sessionStats = null
            return
        }
        val proxyCounters = sessionProxyCounters.takeIf { sessionProxyCountersBaseline == baseline }
        val totals = SessionStatsCalculator.totals(
            startedAtSeconds = baseline.startedAtElapsedRealtimeSeconds,
            // The xray outbound counters start at zero with the engine whose
            // successful connect anchored this session.
            downloadBytesAtStart = 0L,
            uploadBytesAtStart = 0L,
            nowSeconds = SystemClock.elapsedRealtime() / 1000L,
            currentDownloadBytes = proxyCounters?.proxyDown,
            currentUploadBytes = proxyCounters?.proxyUp,
        )
        val unavailable = getString(R.string.latency_unknown)
        sessionStats = SessionStatsUiState(
            uptimeText = formatDuration(totals.uptimeSeconds),
            downloadText = totals.downloadBytes?.let(::formatBytes) ?: unavailable,
            uploadText = totals.uploadBytes?.let(::formatBytes) ?: unavailable,
        )
    }

    private fun formatClockMinute(minuteOfDay: Int): String {
        val normalized = minuteOfDay.coerceIn(0, 24 * 60 - 1)
        return String.format(Locale.getDefault(), "%02d:%02d", normalized / 60, normalized % 60)
    }

    private fun formatDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun formatEpochSeconds(epochSeconds: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
            .format(Date(epochSeconds * 1000L))

    private fun formatDateEpochSeconds(epochSeconds: Long): String =
        DateFormat.getDateInstance(DateFormat.SHORT, Locale.getDefault())
            .format(Date(epochSeconds * 1000L))

    private fun formatTimeOfDay(epochMs: Long): String =
        DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault())
            .format(Date(epochMs))

    private fun refreshTrafficStats() {
        val store = trafficStatsStore
        scope.launch(Dispatchers.IO) {
            val quarter = runCatching { store.quarterHours() }.getOrDefault(emptyList())
            val days = runCatching { store.days() }.getOrDefault(emptyList())
            val months = runCatching { store.months() }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                trafficQuarterHours = quarter
                trafficDays = days
                trafficMonths = months
                trafficNowSec = System.currentTimeMillis() / 1000L
            }
        }
    }

    private fun eraseTrafficStats() {
        val store = trafficStatsStore
        scope.launch(Dispatchers.IO) {
            runCatching { store.clear() }
            refreshTrafficStats()
        }
    }

    private fun openTrafficStats() {
        trafficStatsVisible = true
        refreshTrafficStats()
    }

    private fun formatTrafficTime(startSec: Long, pattern: String): String =
        java.time.Instant.ofEpochSecond(startSec)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))

    private fun formatTrafficTick(startSec: Long, endSec: Long): String {
        val span = endSec - startSec
        return when {
            span < 86_400L -> formatTrafficTime(startSec, "HH:mm")
            span < 28L * 86_400L -> formatTrafficTime(startSec, "dd.MM")
            else -> formatTrafficTime(startSec, "MM.yyyy")
        }
    }

    private fun formatTrafficRange(startSec: Long, endSec: Long): String {
        val span = endSec - startSec
        return when {
            span < 86_400L -> {
                val day = formatTrafficTime(startSec, "dd.MM")
                val from = formatTrafficTime(startSec, "HH:mm")
                val to = formatTrafficTime(endSec, "HH:mm")
                "$day, $from–$to"
            }
            span < 28L * 86_400L -> formatTrafficTime(startSec, "dd.MM")
            else -> formatTrafficTime(startSec, "MM.yyyy")
        }
    }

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
        ConnectionPhase.Selecting,
        -> true
        else -> false
    }

    companion object {
        private const val StateSettingsVisible = "settings_visible"
        private const val StateSettingsRootPage = "settings_root_page"
        private const val StateTrafficStatsVisible = "traffic_stats_visible"
        private const val EndpointPingRefreshMs = 30_000L
        private const val TunnelFailureRefreshMinBackoffMs = 60_000L
        private const val TunnelFailureRefreshPollSliceMs = 4_000L
        private const val NightTunnelFailureRefreshMinBackoffMs = 300_000L
        private const val SessionStatsTickIntervalMs = 1_000L
        private const val StateSettingsPage = "settings_page"
        private const val StateSubscriptionEditorVisible = "subscription_editor_visible"
        private const val SubscriptionRefreshCheckIntervalMs = 60L * 60 * 1000
        private const val AutomaticSubscriptionRefreshRetryMs = 6L * 60 * 60 * 1000
        private const val DebugEndpointInjectionFile = "control-plane-test-endpoint.txt"
        private const val PolicyPrefsName = "policy-prefs"
        private const val VpnDisclosureAcceptedKey = "vpn-disclosure-accepted"
        private const val PrivacyPolicyUrl = "https://vpn.plexus.ing/datenschutz"
        private const val DiagnosticsProviderSuffix = ".diagnostics.provider"
        private const val DefaultSpeedTestBytes = 10L * 1024 * 1024
        private const val SpeedTestWarmupCapBytes = 1L * 1024 * 1024
        private const val ProviderBaselineBytes = 10L * 1024 * 1024
        private const val ProviderBaselineWarmupBytes = 1L * 1024 * 1024
        private const val ProviderBaselineMaxAgeMs = 3L * 60 * 60 * 1000
        private const val RunningUpdateStallThresholdMs = 2L * 60 * 1000
        private const val QueuedUpdateStallThresholdMs = 5L * 60 * 1000
        private const val UpdateDownloadCancelWaitRounds = 60
        private const val UpdateDownloadCancelPollMs = 100L
        private const val FeedbackMaxUserChars = 3500
        private const val FeedbackMaxScreenshots = 5
        private const val FeedbackMaxScreenshotBytes = 8L * 1024 * 1024
    }
}
