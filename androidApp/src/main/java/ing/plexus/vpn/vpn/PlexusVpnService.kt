package ing.plexus.vpn.vpn

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import ing.plexus.vpn.diagnostics.AttemptStageDurations
import ing.plexus.vpn.diagnostics.ConnectAttemptDiagnostics
import ing.plexus.vpn.diagnostics.ConnectFailureDiagnostics
import ing.plexus.vpn.diagnostics.ConnectSuccessDiagnostics
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.update.AppUpdateController
import ing.plexus.vpn.update.AppUpdateNotifier
import ing.plexus.vpn.update.UpdateCheckSource
import ing.plexus.vpn.BuildConfig
import ing.plexus.vpn.R
import ing.plexus.vpn.core.config.XrayConfigCompiler
import ing.plexus.vpn.core.control.BackoffPolicy
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.control.ConnectFailureClassifier
import ing.plexus.vpn.core.control.ConnectOrchestrator
import ing.plexus.vpn.core.control.ConnectPlan
import ing.plexus.vpn.core.control.ConnectProgress
import ing.plexus.vpn.core.control.ConnectRunResult
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.DirectReachabilityRepository
import ing.plexus.vpn.core.control.ConnectionStateMachine
import ing.plexus.vpn.core.control.EarlyTunnelDeathPolicy
import ing.plexus.vpn.core.control.EndpointHealthRepository
import ing.plexus.vpn.core.control.EndpointSelectionPolicy
import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.core.control.PassiveLivenessPolicy
import ing.plexus.vpn.core.control.PassiveThroughputWindowCounter
import ing.plexus.vpn.core.control.ReconnectPolicy
import ing.plexus.vpn.core.control.RelayRebalancePolicy
import ing.plexus.vpn.core.control.StageResult
import ing.plexus.vpn.core.control.ThroughputEvidenceConfig
import ing.plexus.vpn.core.control.ThroughputEvidenceEvaluator
import ing.plexus.vpn.core.control.ThroughputSampleSource
import ing.plexus.vpn.core.control.TunnelQualityPolicy
import ing.plexus.vpn.core.config.VkturnShimConfig
import ing.plexus.vpn.core.control.TransportFailoverPolicy
import ing.plexus.vpn.core.control.TunnelOperations
import ing.plexus.vpn.core.domain.DnsFilterConfig
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.engine.xray.AndroidXrayTransportEngine
import ing.plexus.vpn.net.UnderlyingNetworkSelection
import ing.plexus.vpn.net.NetworkShapeRebuildPolicy
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.net.BootstrapDnsResolverSelector
import ing.plexus.vpn.net.DirectRuReachabilityProber
import ing.plexus.vpn.net.InternetBaselineProber
import ing.plexus.vpn.net.PrimaryTransportProber
import ing.plexus.vpn.net.protectTcpSocketBeforeConnect
import ing.plexus.vpn.reliability.TunnelStartRestorer
import ing.plexus.vpn.reliability.VpnReliabilityController
import ing.plexus.vpn.settings.VpnSettingsStore
import ing.plexus.vpn.telemetry.AvailabilityReporter
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.storage.InstallationIdentityStore
import ing.plexus.vpn.storage.JsonDirectReachabilityStore
import ing.plexus.vpn.storage.JsonlEndpointHealthStore
import ing.plexus.vpn.vkturn.VkturnConnectException
import ing.plexus.vpn.vkturn.VkturnConsentNotifier
import ing.plexus.vpn.vkturn.VkturnRuntime
import ing.plexus.vpn.vkturn.VkturnSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLHandshakeException

class PlexusVpnService : VpnService() {
    private val engine by lazy { AndroidXrayTransportEngine(applicationContext) }
    private val stateMachine = ConnectionStateMachine()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updateCheckJob: kotlinx.coroutines.Job? = null
    private lateinit var settingsStore: VpnSettingsStore
    private lateinit var nightSaverController: NightSaverController
    private lateinit var healthRepository: EndpointHealthRepository
    private lateinit var networkIdentityProvider: AndroidNetworkIdentityProvider
    private lateinit var availabilityReporter: AvailabilityReporter
    private var availabilityFlushJob: Job? = null
    private var lastAvailabilityFlushAtMs = 0L
    private lateinit var installationIdentityStore: InstallationIdentityStore
    private lateinit var directReachabilityRepository: DirectReachabilityRepository
    private val verifier = TunnelTrafficVerifier()
    private val bootstrapDnsSelector = BootstrapDnsResolverSelector()
    /** Bootstrap resolver selection is cached per network key: probing costs
     * up to ~1.5s of connect latency, and a network's filtering posture does
     * not meaningfully change within one attachment. */
    @Volatile private var bootstrapDnsSelection: Pair<String, String?>? = null
    private val primaryTransportProber = PrimaryTransportProber()
    private val directRuProber = DirectRuReachabilityProber()
    private val internetBaselineProber = InternetBaselineProber()
    private var connectJob: Job? = null
    private var splitTunnelSettingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var nightSaverSettingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var dnsFilterSettingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val dnsFilterArtifactStore by lazy { DnsFilterArtifactStore(applicationContext) }
    @Volatile private var appliedNightSaverActive = false
    @Volatile private var blackholeActive = false
    @Volatile private var cachedNightBlockedProcessUids: Set<Int>? = null
    private val nightSaverEnvironmentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> screenInteractive = true
                Intent.ACTION_SCREEN_OFF -> screenInteractive = false
            }
            notificationRefreshSignal.trySend(Unit)
            scheduleRestartIfNightSaverStateChanged()
        }
    }
    private val splitTunnelRestartRunnable = Runnable {
        // No forced close-first rebuild: establishInterface now compares the
        // full interface shape — including the split-tunnel fingerprint and
        // the IPv6 mirror — and replaces the interface fail-closed when the
        // shape drifted, so the restart only pays the rebuild when one is
        // actually needed.
        val pinnedEndpointId = splitTunnelRestartPinnedEndpointId
        splitTunnelRestartPinnedEndpointId = null
        if (tunnel != null) startTunnel(pinnedEndpointId = pinnedEndpointId)
    }
    private val tunnelLock = Any()
    private var tunnel: ParcelFileDescriptor? = null
    private var tunnelOwnerGeneration = 0L
    private var vkturnSession: VkturnSession? = null
    private var vkturnSessionOwnerGeneration = 0L
    private var interfaceShapeKey: String? = null
    private var interfaceIpv6Enabled = false
    private var endpointId: String? = null
    @Volatile private var generation = 0
    private var activeRequest: PendingTunnelStart? = null
    private var ephemeralTunnel = false
    private var activeNetworkKey = "unknown"
    private var lastMonitorProxyDownlinkBytes: Long? = null
    @Volatile private var activeTunDnsServer: String? = null
    private var connectedEndpoint: Endpoint? = null
    private val trafficStatsStore by lazy { ing.plexus.vpn.storage.TrafficStatsStore.getInstance(applicationContext) }
    @Volatile private var trafficMetricsPort = 0
    @Volatile private var trafficMetricsOwnerGeneration = 0L
    private val trafficMetricsLock = Any()
    @Volatile private var trafficSampler: TrafficSampler? = null
    private val networkShapeRebuildPolicy = NetworkShapeRebuildPolicy()
    private var lastShapeRebuildAtMs = -1L
    private var splitTunnelRestartPinnedEndpointId: String? = null
    private val networkShapeEvaluationRunnable = Runnable { evaluateNetworkShapeTransition() }
    private val connectStallWatchdogRunnable = Runnable { checkConnectStall() }
    @Volatile private var connectInFlight = false
    @Volatile private var connectWatchdogSerial = 0L
    private var connectWatchdogSerialCounter = 0L
    @Volatile private var connectStartedAtMs = 0L
    @Volatile private var connectLastProgressAtMs = 0L
    @Volatile private var connectAttemptsStarted = 0
    @Volatile private var connectStallEndpoint: Endpoint? = null
    @Volatile private var connectWatchdogGeneration = 0L
    private val wedgedConnectGenerationsLock = Any()
    private val wedgedConnectGenerations = mutableSetOf<Long>()
    @Volatile private var connectImplementationWedged = false
    /** Connectivity-callback pulses for connect runs parked while the device
     * is fully offline. Conflated on purpose: waiters always re-read the live
     * offline predicate after waking. */
    private val networkAvailableSignal = Channel<Unit>(Channel.CONFLATED)
    private val networkTransitionCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkAvailableSignal.trySend(Unit)
            scheduleNetworkShapeEvaluation()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            networkAvailableSignal.trySend(Unit)
            scheduleNetworkShapeEvaluation()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
            networkAvailableSignal.trySend(Unit)
            scheduleNetworkShapeEvaluation()
        }

        override fun onLost(network: Network) {
            networkAvailableSignal.trySend(Unit)
            scheduleNetworkShapeEvaluation()
        }
    }
    private val debugLogging: Boolean by lazy {
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    private val notificationFactory by lazy { VpnNotificationFactory(applicationContext) }
    private var notificationJob: Job? = null
    private var notificationSessionCounter = 0L
    private val notificationStatsLock = Any()
    private var activeNotificationSession: ActiveNotificationSession? = null
    private var latestNotificationStats: VpnNotificationStats? = null
    private val notificationRefreshSignal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var screenInteractive = true

    private data class ActiveNotificationSession(
        val id: Long,
        val startedAtElapsedMs: Long,
        val metricsPort: Int?,
    )

    override fun onCreate() {
        super.onCreate()
        // Execution-proof breadcrumb: the platform logs service restarts on
        // its own side even when the process never runs, so only lines written
        // here distinguish a real restart from a phantom one (issue #197).
        DiagnosticLog(applicationContext).basic("service.create")
        runCatching { VpnService.prepare(this) }
        socketProtector = { socket -> protect(socket) }
        settingsStore = VpnSettingsStore(applicationContext)
        nightSaverController = NightSaverController(applicationContext, settingsStore)
        healthRepository = EndpointHealthRepository(
            JsonlEndpointHealthStore(applicationContext),
            nowEpochSeconds = { System.currentTimeMillis() / 1000L },
        )
        networkIdentityProvider = AndroidNetworkIdentityProvider(applicationContext)
        availabilityReporter = AvailabilityReporter(
            applicationContext,
            settingsStore,
            networkIdentityProvider,
            baselineProbe = {
                internetBaselineProber.probe(InternetBaselineProbeTimeoutMs) { socket -> protect(socket) }
            },
            classificationScope = serviceScope,
        )
        installationIdentityStore = InstallationIdentityStore(applicationContext)
        directReachabilityRepository = DirectReachabilityRepository(
            JsonDirectReachabilityStore(applicationContext),
            nowEpochSeconds = { System.currentTimeMillis() / 1000L },
        )
        screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive != false
        splitTunnelSettingsListener = settingsStore.registerSplitTunnelChangeListener(::scheduleSplitTunnelRestart)
        nightSaverSettingsListener = settingsStore.registerNightSaverChangeListener(::scheduleNightSaverSettingsRestart)
        dnsFilterSettingsListener = settingsStore.registerDnsFilterChangeListener(::scheduleSplitTunnelRestart)
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                networkTransitionCallback,
            )
        }
        ContextCompat.registerReceiver(
            this,
            nightSaverEnvironmentReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null action is the platform's sticky restart after process death;
        // explicit actions come from the UI or the watchdog. This line is the
        // execution proof the platform-side restart records cannot provide.
        DiagnosticLog(applicationContext).basic(
            "service.startcommand",
            "action" to when (intent?.action) {
                null -> if (intent == null) "null-intent" else "no-action"
                ActionStart -> "start"
                ActionStop -> "stop"
                else -> "other"
            },
            "startId" to startId,
        )
        when (intent?.action) {
            ActionStop -> {
                if (intent.getBooleanExtra(ExtraMarkDesiredOff, true)) {
                    VpnReliabilityController.markUserDisconnected(applicationContext)
                }
                stopTunnel()
            }
            else -> startTunnel(
                ephemeral = intent?.getBooleanExtra(ExtraEphemeralTunnel, false) == true,
            )
        }
        // Explicit stops call stopSelf, so stickiness only covers process death:
        // stock Android may then recreate the service with a null intent, while
        // the JobScheduler watchdog remains the cross-OEM fallback.
        return START_STICKY
    }

    override fun onRevoke() {
        availabilityReporter.endUsage()
        VpnReliabilityController.markUserDisconnected(applicationContext)
        val revokeGeneration = generation
        mainHandler.post {
            if (revokeGeneration != generation) return@post
            generation++
            connectJob?.cancel()
            connectedEndpoint = null
            closeTunnelAvoidingWedgedImplementation()
            publishStoppedIfTunnelInFlight()
            clearSessionStats()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        availabilityReporter.endUsage()
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        splitTunnelSettingsListener?.let(settingsStore::unregisterSplitTunnelChangeListener)
        nightSaverSettingsListener?.let(settingsStore::unregisterPreferenceChangeListener)
        dnsFilterSettingsListener?.let(settingsStore::unregisterPreferenceChangeListener)
        runCatching { unregisterReceiver(nightSaverEnvironmentReceiver) }
        mainHandler.removeCallbacks(networkShapeEvaluationRunnable)
        mainHandler.removeCallbacks(connectStallWatchdogRunnable)
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkTransitionCallback) }
        generation++
        connectJob?.cancel()
        serviceScope.cancel()
        closeTunnelAvoidingWedgedImplementation()
        publishStoppedIfTunnelInFlight()
        clearSessionStats()
        TunnelStateBus.hardLockdownEnabled = null
        TunnelStateBus.alwaysOnEnabled = null
        socketProtector = null
        super.onDestroy()
    }

    private fun startTunnel(ephemeral: Boolean? = null, pinnedEndpointId: String? = null) {
        ephemeral?.let { ephemeralTunnel = it }
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        if (pinnedEndpointId == null) splitTunnelRestartPinnedEndpointId = null
        val pending = TunnelRuntime.pendingStart
        if (pending != null) TunnelRuntime.pendingStart = null
        val request = pending ?: activeRequest ?:
            if (settingsStore.vpnDesiredConnected() && settingsStore.vpnSessionWasConnected()) {
                TunnelStartRestorer.pendingStart(applicationContext)
            } else {
                null
            }
        if (request == null) {
            stateMachine.failed(endpointId, TunnelErrorCodes.MissingClientConfig)
            publishState()
            stopSelf()
            return
        }
        activeRequest = request
        TunnelRuntime.activeStart = request
        activeNetworkKey = networkIdentityProvider.currentNetworkKey()
        // One line per tunnel start is the cheapest reliable place to capture
        // the exemption state: processdeath forensics are meaningless without
        // knowing whether Android was even allowed to keep the process alive.
        DiagnosticLog(applicationContext).basic(
            "reliability.battery",
            "exempt" to batteryOptimizationExempt(),
        )
        startForeground(NotificationId, notification())
        connectJob?.cancel()
        generation++
        val startGeneration = generation
        val preferred = request.endpoints.firstOrNull { it.id == request.preferredEndpointId }
            ?: request.endpoints.firstOrNull()
        endpointId = preferred?.id
        if (networkIdentityProvider.isOffline()) {
            // A completely offline device can only produce local ENETUNREACH
            // noise: fail fast and honestly instead of sweeping the whole
            // inventory. The reliability layer re-arms a network-gated restore
            // exactly like any other connect failure, so the tunnel still
            // comes up the moment a physical network appears.
            DiagnosticLog(applicationContext).basic("connect.offline.skip")
            finishConnectFailure(
                ConnectRunResult.Failure(
                    failureClass = ConnectFailureClass.NetworkUnreachable,
                    endpoint = preferred,
                    attempts = 0,
                ),
                startGeneration,
            )
            return
        }
        stateMachine.selecting(
            preferred?.id ?: "unknown",
            preferred?.let(::localizedEndpointTitle),
            text(R.string.status_selecting_route),
        )
        publishState()
        connectJob = serviceScope.launch {
            val result = runConnect(
                request,
                startGeneration,
                currentEndpointId = connectedEndpoint?.id,
                pinnedEndpointId = pinnedEndpointId,
            )
            if (startGeneration != generation) return@launch
            when (result) {
                is ConnectRunResult.Success -> {
                    if (pinnedEndpointId != null) lastShapeRebuildAtMs = SystemClock.elapsedRealtime()
                    if (!ephemeralTunnel) VpnReliabilityController.markConnected(applicationContext)
                    clearVkturnConsentPrompt()
                    if (blackholeActive) {
                        blackholeActive = false
                        refreshForegroundNotification()
                    }
                    connectedEndpoint = result.endpoint
                    endpointId = result.endpoint.id
                    stateMachine.connected(
                        result.endpoint.id,
                        System.currentTimeMillis() / 1000L,
                        localizedEndpointTitle(result.endpoint),
                    )
                    publishSessionStats()
                    publishState()
                    scheduleNetworkShapeEvaluation()
                    TunnelStateBus.publishVerificationLatency(null)
                    monitorLoop(request, startGeneration, result.latencyMs)
                }
                is ConnectRunResult.Failure -> finishConnectFailure(result, startGeneration)
                ConnectRunResult.NoEndpoints -> finishNoEndpoints(startGeneration)
            }
        }
    }

    /** Suspends an automatic connect while no physical network exists. A fully
     *  offline sweep can only produce local ENETUNREACH noise, so monitor-driven
     *  connects park on connectivity callbacks — plus a slow safety poll in case
     *  callback registration itself failed — instead of burning radio. Returns
     *  false when this connect generation was superseded while parked. */
    private suspend fun awaitPhysicalNetwork(expectedGeneration: Int): Boolean {
        if (!networkIdentityProvider.isOffline()) return expectedGeneration == generation
        DiagnosticLog(applicationContext).basic("connect.offline.wait")
        while (expectedGeneration == generation && networkIdentityProvider.isOffline()) {
            withTimeoutOrNull(OfflineWaitPollMs) { networkAvailableSignal.receive() }
        }
        return expectedGeneration == generation
    }

    private suspend fun runConnect(
        request: PendingTunnelStart,
        startGeneration: Int,
        currentEndpointId: String?,
        pinnedEndpointId: String? = null,
        ignoreCurrentStickiness: Boolean = false,
    ): ConnectRunResult {
        val watchdogSerial = beginConnectAttempt()
        return try {
            val orchestrator = ConnectOrchestrator(
                health = healthRepository,
                backoffPolicy = BackoffPolicy(),
            )
            val operations = AndroidTunnelOperations(
                request.bypassDomains,
                request.splitTunnelMode,
                connectGeneration = watchdogSerial,
            )
            val vkturnCandidates = vkturnCandidates(request.endpoints)
            val failover = TransportFailoverPolicy.plan(
                endpoints = request.endpoints + vkturnCandidates,
                preferredEndpointId = request.preferredEndpointId,
                currentEndpointId = currentEndpointId,
            )
            orchestrator.connect(
                plan = ConnectPlan(
                    endpoints = failover.endpoints,
                    preferredEndpointId = failover.preferredEndpointId,
                    networkKey = activeNetworkKey,
                    currentEndpointId = currentEndpointId,
                    ignoreCurrentStickiness = ignoreCurrentStickiness,
                    selectionTiebreakSalt = installationIdentityStore.id,
                    pinnedEndpointId = pinnedEndpointId,
                    ipv6Available = underlyingHasGlobalIpv6(),
                    // vkturn candidates are appended beyond the regular window, so
                    // they need their own attempt budget on top of the default.
                    maxTotalAttempts = ConnectPlan.DefaultMaxTotalAttempts +
                        failover.endpoints.count { it.protocol == TransportProtocol.AmneziaWg } *
                        ConnectPlan.DefaultMaxAttemptsPerEndpoint,
                ),
                operations = operations,
            ) { progress ->
                if (startGeneration == generation) {
                    publishProgress(progress, operations::stageDurationsFor)
                }
            }
        } finally {
            endConnectAttempt(watchdogSerial)
        }
    }

    private fun beginConnectAttempt(): Long {
        val now = SystemClock.elapsedRealtime()
        val serial = ++connectWatchdogSerialCounter
        connectInFlight = true
        connectWatchdogSerial = serial
        connectWatchdogGeneration = serial
        connectStartedAtMs = now
        connectLastProgressAtMs = now
        connectAttemptsStarted = 0
        connectStallEndpoint = null
        scheduleConnectStallCheck()
        return serial
    }

    private fun endConnectAttempt(serial: Long) {
        if (connectWatchdogSerial != serial) return
        connectInFlight = false
        connectWatchdogSerial = 0L
        mainHandler.removeCallbacks(connectStallWatchdogRunnable)
    }

    private fun scheduleConnectStallCheck() {
        if (!connectInFlight) return
        mainHandler.removeCallbacks(connectStallWatchdogRunnable)
        val now = SystemClock.elapsedRealtime()
        val progressRemainingMs = ConnectProgressStallTimeoutMs - (now - connectLastProgressAtMs)
        val deadlineRemainingMs = ConnectPlan.DefaultTotalConnectTimeoutMs + ConnectStallWatchdogGraceMs -
            (now - connectStartedAtMs)
        mainHandler.postDelayed(
            connectStallWatchdogRunnable,
            minOf(progressRemainingMs, deadlineRemainingMs).coerceAtLeast(250L),
        )
    }

    private fun markConnectImplementationWedged(connectGeneration: Long) {
        if (connectGeneration <= 0L) return
        synchronized(wedgedConnectGenerationsLock) {
            wedgedConnectGenerations += connectGeneration
            connectImplementationWedged = true
        }
    }

    private fun clearConnectImplementationWedged(connectGeneration: Long) {
        synchronized(wedgedConnectGenerationsLock) {
            wedgedConnectGenerations -= connectGeneration
            connectImplementationWedged = wedgedConnectGenerations.isNotEmpty()
        }
    }

    private fun checkConnectStall() {
        if (!connectInFlight) return
        val now = SystemClock.elapsedRealtime()
        val sinceProgressMs = now - connectLastProgressAtMs
        val elapsedMs = now - connectStartedAtMs
        val progressStalled = sinceProgressMs >= ConnectProgressStallTimeoutMs
        val deadlineExceeded = elapsedMs >= ConnectPlan.DefaultTotalConnectTimeoutMs + ConnectStallWatchdogGraceMs
        if (!progressStalled && !deadlineExceeded) {
            scheduleConnectStallCheck()
            return
        }
        DiagnosticLog(applicationContext).basic(
            "connect.stuck",
            "reason" to if (progressStalled) "progress-stall" else "deadline",
            "sinceProgressMs" to sinceProgressMs,
            "elapsedMs" to elapsedMs,
        )
        connectInFlight = false
        markConnectImplementationWedged(connectWatchdogGeneration)
        connectWatchdogSerial = 0L
        mainHandler.removeCallbacks(connectStallWatchdogRunnable)
        generation++
        connectJob?.cancel()
        val stalledEndpoint = connectStallEndpoint
        val endpoint = stalledEndpoint
            ?: activeRequest?.endpoints?.firstOrNull { it.id == endpointId }
        if (stalledEndpoint != null) {
            publishProgress(
                ConnectProgress.AttemptFailed(
                    endpoint = stalledEndpoint,
                    failureClass = ConnectFailureClass.ConnectTimeout,
                    nextEndpoint = null,
                    continuesConnecting = false,
                ),
            )
        }
        finishConnectFailure(
            ConnectRunResult.Failure(
                failureClass = ConnectFailureClass.ConnectTimeout,
                endpoint = endpoint,
                attempts = connectAttemptsStarted,
            ),
            generation,
            wedgedConnectCleanup = true,
        )
    }

    /** The vkturn fallback candidates exist only while all activation gates
     * hold: the subscription carries `#plexus-vkturn` metadata and the combined
     * gocore runtime is bundled. Missing device-peer material is not gated
     * here — the lazy mint at connect time removes the candidate from that run
     * on its own failure. */
    private suspend fun vkturnCandidates(endpoints: List<Endpoint>): List<Endpoint> =
        withContext(Dispatchers.IO) {
            if (!VkturnRuntime.gocorePresent) return@withContext emptyList()
            val networkEligible = EndpointSelectionPolicy.vkturnReserveEligibleOnNetwork(activeNetworkKey)
            if (!networkEligible) {
                return@withContext emptyList()
            }
            if (!settingsStore.vkturnConsentValid(System.currentTimeMillis())) return@withContext emptyList()
            val snapshot = runCatching { EncryptedSubscriptionStore(applicationContext).load() }.getOrNull()
            if (snapshot?.vkturn == null) return@withContext emptyList()
            TransportFailoverPolicy.vkturnCandidates(endpoints)
        }

    private fun publishProgress(
        progress: ConnectProgress,
        stageDurations: (String) -> AttemptStageDurations? = { null },
    ) {
        if (connectInFlight) {
            connectLastProgressAtMs = SystemClock.elapsedRealtime()
            if (progress is ConnectProgress.AttemptStarted) {
                connectAttemptsStarted = progress.attemptNumber
                connectStallEndpoint = progress.endpoint
            }
            scheduleConnectStallCheck()
        }
        when (progress) {
            is ConnectProgress.CandidatesOrdered -> Unit
            is ConnectProgress.AttemptStarted -> {
                if (!ephemeralTunnel) availabilityReporter.recordConnectStarted(progress.endpoint)
                endpointId = progress.endpoint.id
                val title = localizedEndpointTitle(progress.endpoint)
                val detail = if (progress.retryOfEndpoint) {
                    text(R.string.status_retrying_endpoint, title)
                } else {
                    text(R.string.status_trying_endpoint, title)
                }
                stateMachine.connecting(
                    progress.endpoint.id,
                    title,
                    detail,
                    progress.attemptNumber,
                    progress.maxAttempts,
                )
                publishState()
            }
            is ConnectProgress.AttemptFailed -> {
                if (!ephemeralTunnel) {
                    availabilityReporter.recordConnect(
                        progress.endpoint,
                        false,
                        progress.failureClass,
                        null,
                        continuesConnecting = progress.continuesConnecting,
                    )
                    if (progress.nextEndpoint == null) scheduleAvailabilityFlush(PostConnectFlushDelayMs)
                }
                ConnectFailureDiagnostics.write(
                    DiagnosticLog(applicationContext),
                    progress.endpoint,
                    progress.failureClass,
                    terminal = progress.nextEndpoint == null,
                )
                ConnectAttemptDiagnostics.write(
                    DiagnosticLog(applicationContext),
                    progress.endpoint,
                    progress.failureClass,
                    stageDurations(progress.endpoint.id),
                )
                val title = localizedEndpointTitle(progress.endpoint)
                val reason = failureDescription(progress.failureClass)
                val nextEndpoint = progress.nextEndpoint
                val detail = when {
                    nextEndpoint == null -> text(R.string.status_endpoint_failed, title, reason)
                    nextEndpoint.id == progress.endpoint.id ->
                        text(R.string.status_endpoint_failed_retrying, title, reason)
                    else -> text(
                        R.string.status_endpoint_failed_switching,
                        title,
                        reason,
                        localizedEndpointTitle(nextEndpoint),
                    )
                }
                stateMachine.connecting(
                    progress.endpoint.id,
                    title,
                    detail,
                    maxAttempts = stateMachine.snapshot.maxAttempts,
                )
                publishState()
            }
            is ConnectProgress.Backoff -> {
                if (progress.delayMs > 0) {
                    val seconds = ((progress.delayMs + 999L) / 1000L).toInt()
                    stateMachine.connecting(
                        endpointId ?: progress.nextEndpoint?.id ?: "unknown",
                        stateMachine.snapshot.endpointTitle,
                        text(R.string.status_waiting_retry, seconds),
                        maxAttempts = stateMachine.snapshot.maxAttempts,
                    )
                    publishState()
                }
            }
            is ConnectProgress.AttemptSucceeded -> {
                if (!ephemeralTunnel) {
                    availabilityReporter.recordConnect(progress.endpoint, true, null, progress.latencyMs)
                    scheduleAvailabilityFlush(PostConnectFlushDelayMs)
                }
                ConnectSuccessDiagnostics.write(
                    DiagnosticLog(applicationContext),
                    progress.endpoint,
                    progress.latencyMs,
                )
                ConnectAttemptDiagnostics.write(
                    DiagnosticLog(applicationContext),
                    progress.endpoint,
                    null,
                    stageDurations(progress.endpoint.id),
                )
            }
        }
    }

    private suspend fun monitorLoop(
        request: PendingTunnelStart,
        startGeneration: Int,
        initialConnectLatencyMs: Long?,
    ) {
        val sampler = TrafficSampler(
            applicationContext,
            trafficStatsStore,
            excludedPackages = {
                if (settingsStore.splitTunnelAppsEnabled() &&
                    settingsStore.splitTunnelAppsMode() == SplitTunnelMode.Exclude
                ) {
                    settingsStore.splitTunnelExclusions()
                } else {
                    emptySet()
                }
            },
        )
        trafficSampler = sampler
        var lastCompactionDay = -1L
        var consecutiveFailures = 0
        var consecutiveSuccesses = 0
        var reconnectRound = 0
        // Early-death bookkeeping: the window anchors at connect success and
        // re-anchors on a physical network change, because on a fresh network
        // the route is re-proven from scratch and a flow that dies within the
        // window is the same verified-then-killed signature.
        var earlyDeathWindowStartMs = SystemClock.elapsedRealtime()
        var firstVerifyFailureAtMs: Long? = null
        var reserveSinceMs: Long? = null
        var lastRecoveryProbeAtMs = 0L
        var nextDirectRuProbeAtMs = 0L
        var recoverySuppressedUntilMs = 0L
        var activeMonitorRequest = request
        var rebalanceBeforeEndpoints: List<Endpoint>? = null
        var rebalanceAfterEndpoints: List<Endpoint>? = null
        var rebalanceDueAtMs: Long? = null
        val recoverySuccesses = mutableMapOf<String, Int>()
        val throughputWindowCounter = PassiveThroughputWindowCounter()
        val throughputEvidenceConfig = ThroughputEvidenceConfig()
        var throughputAttributionKey: String? = null
        var throughputDemotionSeen = false
        var throughputQualityTriggerPending = false
        var qualityEvidence = TunnelQualityPolicy.EvidenceState()
        var qualityAttributionKey: String? = null
        var lastQualityProbeAtMs = SystemClock.elapsedRealtime()
        var qualityReferenceCache: QualityReferenceMeasurement? = null
        val qualityBaselineLatenciesMs = mutableMapOf<String, Long>()
        var lastLoggedNetworkKey: String? = null
        var lastVerifySuccessLogAtMs = 0L
        val recoveryDiagnosticLog = DiagnosticLog(applicationContext)
        recoveryDiagnosticLog.verbose(
            "reserve.recovery.monitor",
            "requestEndpoints" to request.endpoints.size,
            "primaryEndpoints" to request.endpoints.count { TransportFailoverPolicy.isPrimaryTransport(it) },
            "reserveEndpoints" to request.endpoints.count { TransportFailoverPolicy.isReserveTransport(it) },
        )

        fun qualityKey(endpoint: Endpoint, networkKey: String): String = endpoint.id + "|" + networkKey

        /** Best awake-time latency this route already demonstrated on this
         *  network. Keeping the minimum of fresh-connect and healthy monitor
         *  verification makes degradation relative to the route's own proven
         *  capability instead of a fleet-wide latency target. */
        fun noteQualityBaseline(endpoint: Endpoint, latencyMs: Long?, networkKey: String? = null) {
            if (latencyMs == null || latencyMs <= 0L) return
            val key = qualityKey(endpoint, networkKey ?: networkIdentityProvider.currentNetworkKey())
            val current = qualityBaselineLatenciesMs[key]
            if (current == null && qualityBaselineLatenciesMs.size >= QualityBaselineMaxEntries) {
                qualityBaselineLatenciesMs.remove(qualityBaselineLatenciesMs.keys.first())
            }
            if (current == null || latencyMs < current) qualityBaselineLatenciesMs[key] = latencyMs
        }

        fun throughputDemotedNow(endpoint: Endpoint): Boolean {
            val state = healthRepository.recordFor(endpoint.id, activeNetworkKey)?.throughputState ?: return false
            return ThroughputEvidenceEvaluator.effectiveState(
                state,
                healthRepository.currentEpochSeconds(),
                throughputEvidenceConfig,
            ).demoted
        }

        /** Monitor probes hit the same unbounded platform DNS resolution as
         *  connect verification, so they ride the same sacrificial hard-budget
         *  worker; an abandoned probe degrades to an ordinary failed result. */
        fun <T> monitorProbeWithHardBudget(
            timeoutMs: Long,
            threadName: String,
            probeKind: String,
            fallback: T,
            block: () -> T,
        ): T = ProbeHardBudget.run(
            timeoutMs = timeoutMs,
            graceMs = ProbeHardBudgetGraceMs,
            threadName = threadName,
            fallback = fallback,
            onAbandoned = {
                recoveryDiagnosticLog.basic(
                    "monitor.probe.abandoned",
                    "probe" to probeKind,
                    "timeoutMs" to timeoutMs,
                )
            },
            block = block,
        )

        connectedEndpoint?.let { noteQualityBaseline(it, initialConnectLatencyMs) }

        suspend fun recoveryTarget(endpoint: Endpoint): Endpoint? {
            if (!TransportFailoverPolicy.isReserveTransport(endpoint)) return null
            val currentReserveSince = reserveSinceMs
            if (currentReserveSince == null) {
                recoveryDiagnosticLog.verbose(
                    "reserve.recovery.skip",
                    "reason" to "no-reserve-since",
                    "activeProtocol" to endpoint.protocol,
                    "activeRouteClass" to endpoint.routeClass,
                )
                return null
            }
            val since = currentReserveSince
            val now = SystemClock.elapsedRealtime()
            if (now - since < ReserveMinimumDwellMs || now < recoverySuppressedUntilMs) {
                recoveryDiagnosticLog.verbose(
                    "reserve.recovery.skip",
                    "reason" to "dwell-or-holddown",
                    "reserveAgeMs" to now - since,
                    "holddownRemainingMs" to (recoverySuppressedUntilMs - now).coerceAtLeast(0L),
                    "activeProtocol" to endpoint.protocol,
                    "activeRouteClass" to endpoint.routeClass,
                )
                return null
            }
            val probeIntervalMs = if (nightSaverController.activeNow()) NightRecoveryProbeIntervalMs else RecoveryProbeIntervalMs
            if (now - lastRecoveryProbeAtMs < probeIntervalMs) {
                recoveryDiagnosticLog.verbose(
                    "reserve.recovery.skip",
                    "reason" to "interval",
                    "remainingMs" to probeIntervalMs - (now - lastRecoveryProbeAtMs),
                    "nightSaver" to nightSaverController.activeNow(),
                )
                return null
            }
            lastRecoveryProbeAtMs = now
            val allRecoveryPrimaries = TransportFailoverPolicy.recoveryPrimaries(activeMonitorRequest.endpoints, endpoint)
            val primaries = allRecoveryPrimaries.take(RecoveryProbeEndpointLimit)
            if (primaries.isEmpty()) {
                recoveryDiagnosticLog.verbose(
                    "reserve.recovery.skip",
                    "reason" to "no-primaries",
                    "requestEndpoints" to activeMonitorRequest.endpoints.size,
                    "sameExitEndpoints" to activeMonitorRequest.endpoints.count { TransportFailoverPolicy.sameExit(it, endpoint) },
                    "supportedSameExitEndpoints" to activeMonitorRequest.endpoints.count {
                        it.protocol != TransportProtocol.Unsupported && TransportFailoverPolicy.sameExit(it, endpoint)
                    },
                    "activeProtocol" to endpoint.protocol,
                    "activeRouteClass" to endpoint.routeClass,
                )
                return null
            }
            recoveryDiagnosticLog.verbose(
                "reserve.recovery.probe.start",
                "candidates" to primaries.size,
                "allPrimaries" to allRecoveryPrimaries.size,
                "directCandidates" to primaries.count { it.routeClass == EndpointRouteClass.Direct },
                "relayCandidates" to primaries.count { it.routeClass == EndpointRouteClass.MskRelay },
                "activeProtocol" to endpoint.protocol,
                "activeRouteClass" to endpoint.routeClass,
            )
            val outcomes = withContext(Dispatchers.IO) {
                coroutineScope {
                    primaries.map { candidate ->
                        async {
                            candidate to primaryTransportProber.probe(candidate, RecoveryProbeTimeoutMs) { socket ->
                                protect(socket)
                            }
                        }
                    }.awaitAll()
                }
            }
            var ready: Endpoint? = null
            var successCount = 0
            var failureCount = 0
            for ((candidate, result) in outcomes) {
                recoveryDiagnosticLog.verbose(
                    "reserve.recovery.probe.outcome",
                    "routeClass" to candidate.routeClass,
                    "success" to result.success,
                    "failureClass" to result.failureClass,
                    "latencyMs" to result.latencyMs,
                )
                if (result.success) {
                    successCount++
                    healthRepository.recordPassiveSuccess(candidate.id, activeNetworkKey, result.latencyMs)
                    val count = (recoverySuccesses[candidate.id] ?: 0) + 1
                    recoverySuccesses[candidate.id] = count
                    if (ready == null && count >= RequiredRecoverySuccesses) ready = candidate
                } else {
                    failureCount++
                    healthRepository.recordPassiveFailure(
                        candidate.id,
                        activeNetworkKey,
                        result.failureClass ?: ConnectFailureClass.ConnectTimeout,
                    )
                    recoverySuccesses[candidate.id] = 0
                }
            }
            recoveryDiagnosticLog.verbose(
                "reserve.recovery.probe.batch",
                "candidates" to outcomes.size,
                "successes" to successCount,
                "failures" to failureCount,
                "ready" to (ready != null),
                "readyRouteClass" to ready?.routeClass,
            )
            return ready
        }

        suspend fun reconnect(
            endpoint: Endpoint,
            detail: String,
            reason: String,
            pinnedEndpointId: String? = null,
            ignoreCurrentStickiness: Boolean = false,
        ): Boolean {
            stateMachine.reconnecting(
                endpoint.id,
                localizedEndpointTitle(endpoint),
                detail,
            )
            publishState()
            // The offline guard lives here and not only on the monitor tick:
            // the network can still drop between the tick's own check and this
            // reconnect, and the sweep must wait rather than harvest local
            // ENETUNREACH noise.
            if (!awaitPhysicalNetwork(startGeneration)) return false
            val reconnectResult = runConnect(
                activeMonitorRequest,
                startGeneration,
                currentEndpointId = endpoint.id,
                pinnedEndpointId = pinnedEndpointId,
                ignoreCurrentStickiness = ignoreCurrentStickiness,
            )
            if (startGeneration != generation) return false
            // One line per monitor-driven reconnect is the forensic backbone of
            // any "tunnel was dead" investigation: why the loop reconnected and
            // whether the attempt settled. Per-attempt detail already rides the
            // connect.success/connect.failure events emitted inside runConnect.
            val outcome: String
            val settled: Boolean
            when (reconnectResult) {
                is ConnectRunResult.Success -> {
                    val now = SystemClock.elapsedRealtime()
                    clearVkturnConsentPrompt()
                    connectedEndpoint = reconnectResult.endpoint
                    endpointId = reconnectResult.endpoint.id
                    consecutiveSuccesses = 0
                    earlyDeathWindowStartMs = now
                    firstVerifyFailureAtMs = null
                    qualityEvidence = TunnelQualityPolicy.EvidenceState()
                    throughputQualityTriggerPending = false
                    lastQualityProbeAtMs = now
                    noteQualityBaseline(reconnectResult.endpoint, reconnectResult.latencyMs)
                    if (TransportFailoverPolicy.isReserveTransport(reconnectResult.endpoint)) {
                        if (reserveSinceMs == null) reserveSinceMs = now
                        if (pinnedEndpointId != null && reconnectResult.endpoint.id != pinnedEndpointId) {
                            recoverySuppressedUntilMs = now + FailedRecoveryHolddownMs
                            recoverySuccesses.clear()
                        }
                    } else {
                        reserveSinceMs = null
                        recoverySuppressedUntilMs = 0L
                        recoverySuccesses.clear()
                    }
                    stateMachine.connected(
                        reconnectResult.endpoint.id,
                        System.currentTimeMillis() / 1000L,
                        localizedEndpointTitle(reconnectResult.endpoint),
                    )
                    publishSessionStats()
                    publishState()
                    scheduleNetworkShapeEvaluation()
                    outcome = "success"
                    settled = true
                }
                is ConnectRunResult.Failure -> {
                    finishConnectFailure(reconnectResult, startGeneration)
                    outcome = "failure"
                    settled = false
                }
                ConnectRunResult.NoEndpoints -> {
                    finishNoEndpoints(startGeneration)
                    outcome = "no-endpoints"
                    settled = false
                }
            }
            recoveryDiagnosticLog.basic(
                "monitor.reconnect",
                "reason" to reason,
                "outcome" to outcome,
            )
            return settled
        }

        /** Whitelist-mode evidence gathering for vkturn sessions: credential-free
         * direct RU probes outside the tunnel. Three consecutive failed rounds
         * suppress bypass routing, three consecutive successes restore it; a
         * flip reconnects the same endpoint so the next compile emits matching
         * rules. Probe targets are compile-time constants — only outcome kinds
         * and counts reach diagnostics. Returns false when the caller must
         * leave the loop. */
        suspend fun probeDirectRuReachability(endpoint: Endpoint, nightSaverActive: Boolean): Boolean {
            val now = SystemClock.elapsedRealtime()
            val intervalMs = if (nightSaverActive) NightDirectRuProbeIntervalMs else DirectRuProbeIntervalMs
            if (now < nextDirectRuProbeAtMs) return true
            // The cadence carries 0–100% random extra slack per round: a fixed
            // interval repeating in the same order is a behavioral DPI rhythm,
            // jittered rounds are not.
            nextDirectRuProbeAtMs = now + intervalMs + java.util.concurrent.ThreadLocalRandom.current().nextLong(intervalMs + 1)
            val (outcome, wasSuppressed, suppressed) = withContext(Dispatchers.IO) {
                val result = directRuProber.probe(DirectRuProbeTimeoutMs) { socket -> protect(socket) }
                Triple(
                    result,
                    directReachabilityRepository.bypassSuppressed(activeNetworkKey),
                    directReachabilityRepository.recordProbeOutcome(
                        activeNetworkKey,
                        result.reachable,
                    ),
                )
            }
            DiagnosticLog(applicationContext).verbose(
                "vkturn.direct_probe",
                "reachable" to outcome.reachable,
                "succeeded" to outcome.succeededTargets,
                "failed" to outcome.failedTargets,
                "suppressed" to suppressed,
            )
            if (suppressed == wasSuppressed) return true
            return reconnect(
                endpoint,
                text(R.string.status_reconnecting),
                reason = "directru-flip",
                pinnedEndpointId = endpoint.id,
            )
        }

        suspend fun storedSubscriptionEndpoints(): List<Endpoint>? = withContext(Dispatchers.IO) {
            runCatching { EncryptedSubscriptionStore(applicationContext).load()?.endpoints }.getOrNull()
        }

        fun rebalanceDecision(before: List<Endpoint>, after: List<Endpoint>): RelayRebalancePolicy.Decision? =
            RelayRebalancePolicy.evaluate(
                beforeEndpoints = before,
                afterEndpoints = after,
                currentEndpointId = connectedEndpoint?.id,
                networkKey = activeNetworkKey,
                tiebreakSalt = installationIdentityStore.id,
            )

        while (true) {
            // Probe traffic rides the tunnel and is metered against the user's
            // server-side quota, so a fixed 15 s cadence would cost tens of MB
            // per day. The interval stretches once the tunnel proves stable and
            // contracts back on any failure, keeping failure detection fast at
            // the cost of steady-state probe volume.
            val nightSaverActive = nightSaverController.activeNow()
            val intervalMs = if (nightSaverActive) {
                if (consecutiveSuccesses >= MonitorSteadyAfterSuccesses) NightMonitorSteadyIntervalMs else NightMonitorIntervalMs
            } else if (consecutiveSuccesses >= MonitorSteadyAfterSuccesses) {
                MonitorSteadyIntervalMs
            } else {
                MonitorIntervalMs
            }
            val boundaryMs = nightSaverController.millisUntilScheduleBoundary()
            delay(if (boundaryMs == null) intervalMs else minOf(intervalMs, boundaryMs))
            if (startGeneration != generation) return
            // A completely offline device cannot verify or reconnect: parking
            // the tick instead of letting it fail keeps offline ENETUNREACH
            // noise out of endpoint health and the availability matrix. The
            // connectivity callback wakes the wait the moment a physical
            // network exists again.
            if (!awaitPhysicalNetwork(startGeneration)) return
            // The system lockdown/always-on flags can flip in either direction
            // while the tunnel stays up (the user toggles them in the system
            // settings), and establish() only samples them once per interface.
            // Re-reading them here costs one local binder call per monitor tick
            // and keeps the kill-switch and enrollment UI from advertising a
            // stale protection state.
            sampleSystemTunnelSwitches()
            // Traffic accounting rides the monitor loop because it is the one
            // reliably alive context on long-running tunnels. Sampling is a
            // loopback-only HTTP read plus Android counters, so it costs no
            // metered traffic; bucket granularity is 15 minutes, hence even
            // the stretched night cadence loses nothing but crash-tail bytes.
            val samplePort = trafficMetricsPort
            if (samplePort > 0) {
                withContext(Dispatchers.IO) {
                    runCatching { sampler.sampleOnce(samplePort, System.currentTimeMillis() / 1000L) }
                    val currentDay = System.currentTimeMillis() / 86_400_000L
                    if (currentDay != lastCompactionDay) {
                        lastCompactionDay = currentDay
                        runCatching { trafficStatsStore.compact(System.currentTimeMillis() / 1000L) }
                    }
                }
            }
            val nightSaverNow = nightSaverController.activeNow()
            if (nightSaverNow != appliedNightSaverActive) {
                scheduleSplitTunnelRestart()
                return
            }
            // The monitor loop is the one reliably alive context on
            // long-running tunnels, and the machine hosts are reachable
            // exactly while the tunnel is up. The shared rate limiter in the
            // controller paces the actual network fetches, so attempting the
            // check every iteration is close to free; fire-and-forget on the
            // service scope so update detection never delays health probing.
            if (!nightSaverNow && BuildConfig.FLAVOR == "full") {
                val controller = AppUpdateController(applicationContext)
                val notifier = AppUpdateNotifier(applicationContext)
                val supportedAbis = android.os.Build.SUPPORTED_ABIS.toList()
                val diagnosticLog = DiagnosticLog(applicationContext)
                val unnotifiedDiscovery = notifier.hasUnnotifiedDiscoveredUpdate(
                    controller,
                    BuildConfig.VERSION_CODE,
                    supportedAbis,
                )
                val updateFetchDue = controller.updateCheckDue(System.currentTimeMillis())
                // The not-due branch intentionally writes nothing: one verbose
                // line per monitor tick produced three quarters of every
                // exported ring and evicted the forensic evidence the ring
                // exists for. Actual checks remain fully traced through
                // update.job.start/check/fetch events.
                val updateCheckWanted = unnotifiedDiscovery || updateFetchDue
                if (updateCheckWanted && updateCheckJob?.isActive != true) {
                    diagnosticLog.basic("update.job.start")
                    val jobStartedAtMs = SystemClock.elapsedRealtime()
                    updateCheckJob = serviceScope.launch(Dispatchers.IO) {
                        var outcome = "failed"
                        try {
                            outcome = notifier.checkAndNotify(
                                controller,
                                BuildConfig.VERSION_CODE,
                                supportedAbis,
                                diagnosticLog,
                            ).wireValue
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            outcome = "cancelled"
                            throw cancelled
                        } catch (failure: Exception) {
                            diagnosticLog.basic(
                                "update.job.failure",
                                "error" to failure,
                            )
                        } finally {
                            diagnosticLog.basic(
                                "update.job.finish",
                                "outcome" to outcome,
                                "durationMs" to (SystemClock.elapsedRealtime() - jobStartedAtMs),
                            )
                        }
                    }
                }
            }
            // Availability upload cadence: measurement timestamps carry the
            // evidence, so delivery can stay lazy — a few times per hour while
            // the tunnel is up plus the post-connect trigger and app-foreground
            // flushes. Timeliness would only cost radio without making the data
            // any truer.
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastAvailabilityFlushAtMs >= MonitorAvailabilityFlushIntervalMs) {
                lastAvailabilityFlushAtMs = nowMs
                scheduleAvailabilityFlush(0L)
            }
            val endpoint = connectedEndpoint ?: return
            if (TransportFailoverPolicy.isReserveTransport(endpoint)) {
                if (reserveSinceMs == null) reserveSinceMs = SystemClock.elapsedRealtime()
            } else {
                reserveSinceMs = null
                recoverySuccesses.clear()
            }
            activeNetworkKey = networkIdentityProvider.currentNetworkKey()
            if (activeNetworkKey != lastLoggedNetworkKey) {
                // First tick establishes the baseline; later lines are genuine
                // transitions. Network identity is already the coarse key used
                // for health memory — type plus capability booleans only, never
                // SSIDs or operator ids beyond the existing key shape.
                val facts = networkIdentityProvider.currentNetworkFacts()
                recoveryDiagnosticLog.basic(
                    "network.change",
                    "type" to facts.type,
                    "ipv6" to underlyingHasGlobalIpv6(),
                    "validated" to facts.validated,
                )
                lastLoggedNetworkKey = activeNetworkKey
                earlyDeathWindowStartMs = SystemClock.elapsedRealtime()
            }
            if (endpoint.protocol == TransportProtocol.AmneziaWg &&
                !EndpointSelectionPolicy.vkturnReserveEligibleOnNetwork(activeNetworkKey)
            ) {
                recoveryDiagnosticLog.basic("vkturn.geo.exit")
                if (!reconnect(
                        endpoint,
                        text(R.string.status_reconnecting),
                        reason = "vkturn-geo-exit",
                        ignoreCurrentStickiness = true,
                    )
                ) {
                    return
                }
                continue
            }
            val refreshedEndpoints = storedSubscriptionEndpoints()
            if (refreshedEndpoints != null && refreshedEndpoints != activeMonitorRequest.endpoints) {
                val decision = rebalanceDecision(activeMonitorRequest.endpoints, refreshedEndpoints)
                if (decision == null) {
                    rebalanceBeforeEndpoints = null
                    rebalanceAfterEndpoints = null
                    rebalanceDueAtMs = null
                } else {
                    rebalanceBeforeEndpoints = activeMonitorRequest.endpoints
                    rebalanceAfterEndpoints = refreshedEndpoints
                    rebalanceDueAtMs = SystemClock.elapsedRealtime() + decision.delayMs
                }
                // Even without a forced rebalance, later failure reconnects must
                // use the fresh inventory/priority snapshot rather than the one
                // frozen at tunnel start.
                activeMonitorRequest = activeMonitorRequest.copy(endpoints = refreshedEndpoints)
                activeRequest = activeMonitorRequest
                TunnelRuntime.activeStart = activeMonitorRequest
            }
            val dueRebalanceAt = rebalanceDueAtMs
            if (dueRebalanceAt != null && SystemClock.elapsedRealtime() >= dueRebalanceAt) {
                rebalanceDueAtMs = null
                val before = rebalanceBeforeEndpoints
                val expectedAfter = rebalanceAfterEndpoints
                val latest = storedSubscriptionEndpoints()
                val stillNeeded = if (before != null && latest != null && latest == expectedAfter) {
                    rebalanceDecision(before, latest)
                } else {
                    null
                }
                if (stillNeeded != null) {
                    recoveryDiagnosticLog.verbose("relay.rebalance", "reason" to stillNeeded.reason.name)
                    if (!reconnect(
                            endpoint,
                            text(R.string.status_reconnecting),
                            reason = "relay-rebalance",
                            ignoreCurrentStickiness = true,
                        )
                    ) {
                        return
                    }
                    continue
                }
            }
            val engineRunning = withContext(Dispatchers.IO) {
                runCatching { engine.isRunning() }.getOrDefault(false)
            }
            // Passive liveness: user traffic already crossing the tunnel proves
            // it better than any synthetic probe — and the probe itself rides
            // the tunnel, so skipping it is exactly the radio/quota saving this
            // loop exists for. The proof input is the proxy outbound's downlink
            // counter — bytes the exit genuinely sent back. Any broader counter
            // (uid-level or interface-level) also grows in a fully blackholed
            // tunnel, because the core keeps answering the apps' TCP state
            // machine locally, the kernel keeps retransmitting undeliverable
            // bytes and every retry writes into the void — which used to
            // suppress the probe forever exactly when it was needed most.
            // The threshold filters the previous iteration's own probe bytes
            // and xray's idle chatter out of the evidence.
            val trafficNow = trafficBytes()
            val throughputKey = qualityKey(endpoint, activeNetworkKey)
            if (throughputAttributionKey != throughputKey) {
                throughputWindowCounter.reset()
                throughputAttributionKey = throughputKey
            }
            if (qualityAttributionKey != throughputKey) {
                qualityAttributionKey = throughputKey
                qualityEvidence = TunnelQualityPolicy.EvidenceState()
                throughputQualityTriggerPending = false
                throughputDemotionSeen = throughputDemotedNow(endpoint)
            }
            // Episode expiry is time-based even when passive bytes suppress the
            // next probe for a few minutes; otherwise availability would keep
            // counting degraded time after the evidence window has closed.
            if (TunnelQualityPolicy.evidenceExpired(nowMs, qualityEvidence.lastDegradedAtMs)) {
                qualityEvidence = TunnelQualityPolicy.EvidenceState()
            }
            if (nightSaverNow || TunnelStateBus.explicitThroughputMeasurementActive) {
                // Explicit measurements are recorded once as speedtest evidence.
                // Night windows deliberately wake only every few minutes, so the
                // fixed passive byte window would otherwise smear one short burst
                // across the whole sleep interval and produce false evidence.
                // Resetting the window prevents the same bytes from being counted
                // a second time as independent poor/good evidence either way.
                throughputWindowCounter.reset()
            } else {
                throughputWindowCounter.observe(trafficNow, SystemClock.elapsedRealtime())?.let { window ->
                    // The cached provider baseline is the fallback reference when
                    // no same-exit sibling was ever measured on this network;
                    // without it a hash-pinned congested relay could never
                    // accumulate poor verdicts. Roaming networks never carry a
                    // baseline, so the fallback simply stays absent there.
                    val baselineMbps = if (networkIdentityProvider.currentPhysicalNetworkIsNonRoaming()) {
                        settingsStore.providerBaselineMbps(
                            activeNetworkKey,
                            System.currentTimeMillis(),
                            BaselineReferenceMaxAgeMs,
                        )
                    } else {
                        null
                    }
                    healthRepository.recordThroughputSample(
                        endpointId = endpoint.id,
                        networkKey = activeNetworkKey,
                        bytes = window.bytes,
                        durationMs = window.durationMs,
                        source = ThroughputSampleSource.PassiveTraffic,
                        siblingEndpointIds = activeMonitorRequest.endpoints
                            .filter { TransportFailoverPolicy.sameExit(it, endpoint) }
                            .map { it.id }
                            .toSet(),
                        baselineReferenceMbps = baselineMbps,
                    )
                }
            }
            val throughputDemoted = throughputDemotedNow(endpoint)
            if (throughputDemoted && !throughputDemotionSeen) throughputQualityTriggerPending = true
            throughputDemotionSeen = throughputDemoted
            val proxyDownlinkNow = withContext(Dispatchers.IO) {
                val metricsPortNow = trafficMetricsPort
                if (engineRunning && metricsPortNow > 0) {
                    runCatching { XrayOutboundMetrics.fetch(metricsPortNow)?.proxyDown }.getOrNull()
                } else {
                    null
                }
            }
            val passiveProven = PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = lastMonitorProxyDownlinkBytes,
                currentDownlinkBytes = proxyDownlinkNow,
                thresholdBytes = PassiveTrafficThresholdBytes,
            )
            if (proxyDownlinkNow != null) lastMonitorProxyDownlinkBytes = proxyDownlinkNow
            // Passive byte delivery proves liveness, not quality: trickling
            // traffic is exactly how a shaped route can look healthy for hours.
            // While passive evidence suppresses the ordinary probe cadence, a
            // low-rate quality probe still samples real tunnel latency. A first
            // degraded sample and a contradictory hard failure both accelerate
            // one confirmation probe instead of waiting for the passive cadence.
            // DNS stays plane-specific evidence: passive bytes prove the TCP
            // path, so only the full latency probe carries quality evidence.
            val dnsServer = activeTunDnsServer.takeIf { dnsCanaryFollowsTunnelPath() }
            val qualityProbeIntervalMs = if (nightSaverNow) NightQualityProbeIntervalMs else QualityProbeIntervalMs
            val qualityProbeDue = nowMs - lastQualityProbeAtMs >= qualityProbeIntervalMs
            val activeProbeNeeded = !passiveProven ||
                consecutiveFailures > 0 ||
                qualityEvidence.confirmationProbePending ||
                qualityProbeDue
            val activeProbeRan = engineRunning && activeProbeNeeded
            val passiveEvidenceOnly = passiveProven && !activeProbeNeeded
            val probe = if (!engineRunning) {
                TunnelTrafficVerifier.Result(false)
            } else if (activeProbeNeeded) {
                withContext(Dispatchers.IO) {
                    monitorProbeWithHardBudget(
                        timeoutMs = MonitorProbeTimeoutMs,
                        threadName = "tunnel-monitor-verify-hard-budget",
                        probeKind = "verify",
                        fallback = TunnelTrafficVerifier.Result(
                            success = false,
                            failureLayer = TunnelTrafficVerifier.FailureLayer.Tcp,
                        ),
                    ) {
                        verifier.verifyOnce(MonitorProbeTimeoutMs, dnsServer)
                    }
                }
            } else if (passiveProven && dnsServer != null) {
                withContext(Dispatchers.IO) {
                    monitorProbeWithHardBudget(
                        timeoutMs = MonitorProbeTimeoutMs,
                        threadName = "tunnel-monitor-dns-hard-budget",
                        probeKind = "dns",
                        fallback = TunnelTrafficVerifier.Result(
                            success = false,
                            dnsOutcome = InTunnelDnsCanary.Outcome.Timeout,
                            failureLayer = TunnelTrafficVerifier.FailureLayer.Dns,
                        ),
                    ) {
                        verifier.verifyDnsOnly(dnsServer, MonitorProbeTimeoutMs)
                    }
                }
            } else {
                TunnelTrafficVerifier.Result(true)
            }
            if (activeProbeRan) {
                lastQualityProbeAtMs = SystemClock.elapsedRealtime()
            }
            var qualityTriggerSource = if (throughputQualityTriggerPending) "throughput" else null
            var qualityProbeLatencyMs: Long? = null
            var qualityBaselineMs: Long? = null
            var qualityReferenceLatencyMs: Long? = null
            if (engineRunning && probe.success) {
                if (activeProbeRan) {
                    val latencyMs = probe.latencyMs
                    if (latencyMs != null) {
                        qualityProbeLatencyMs = latencyMs
                        TunnelStateBus.publishVerificationLatency(latencyMs)
                        val qualityNowMs = SystemClock.elapsedRealtime()
                        val key = qualityKey(endpoint, activeNetworkKey)
                        val baselineMs = qualityBaselineLatenciesMs[key]
                        qualityBaselineMs = baselineMs
                        if (latencyMs >= TunnelQualityPolicy.degradedThresholdMs(baselineMs)) {
                            // The physical-network reference runs only after the
                            // tunnel sample is already a degradation candidate.
                            // It is the false-positive veto for genuinely slow or
                            // whitelist-limited upstreams; when it cannot prove a
                            // fast global reference, the route is not blamed.
                            val cachedReference = qualityReferenceCache?.takeIf {
                                it.networkKey == activeNetworkKey &&
                                    qualityNowMs - it.measuredAtMs <= QualityReferenceCacheMs
                            }
                            val referenceMeasurement = cachedReference ?: QualityReferenceMeasurement(
                                networkKey = activeNetworkKey,
                                result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        monitorProbeWithHardBudget(
                                            timeoutMs = QualityReferenceProbeTimeoutMs,
                                            threadName = "tunnel-monitor-reference-hard-budget",
                                            probeKind = "reference",
                                            fallback = null,
                                        ) {
                                            internetBaselineProber.probeDetailed(
                                                QualityReferenceProbeTimeoutMs,
                                                // The dominant healthy tunnel probe is Cloudflare's trace endpoint;
                                                // comparing against the same global reference avoids mistaking a
                                                // target-specific slowdown for route degradation.
                                                preferredGlobalTarget = InternetBaselineProber.CloudflareGlobalTarget,
                                            ) { socket ->
                                                protect(socket)
                                            }
                                        }
                                    }.getOrNull()
                                },
                                measuredAtMs = qualityNowMs,
                            ).also { qualityReferenceCache = it }
                            qualityReferenceLatencyMs = referenceMeasurement.result?.globalLatencyMs
                            if (cachedReference == null) {
                                referenceMeasurement.result?.let {
                                    availabilityReporter.seedBaselineState(it.state, activeNetworkKey)
                                }
                            }
                        }
                        val verdict = TunnelQualityPolicy.evaluate(
                            probeLatencyMs = latencyMs,
                            connectBaselineLatencyMs = baselineMs,
                            directReferenceLatencyMs = qualityReferenceLatencyMs,
                        )
                        qualityEvidence = TunnelQualityPolicy.nextEvidence(qualityEvidence, verdict, qualityNowMs)
                        if (verdict == TunnelQualityPolicy.Verdict.Healthy) {
                            noteQualityBaseline(endpoint, latencyMs, activeNetworkKey)
                        }
                        if (verdict != TunnelQualityPolicy.Verdict.Healthy) {
                            recoveryDiagnosticLog.verbose(
                                "monitor.quality.evidence",
                                "routeId" to endpoint.routeId,
                                "routeClass" to endpoint.routeClass,
                                "protocol" to endpoint.protocol,
                                "verdict" to verdict,
                                "latencyMs" to latencyMs,
                                "baselineMs" to baselineMs,
                                "directReferenceMs" to qualityReferenceLatencyMs,
                                "degradedEvidence" to qualityEvidence.degradedCount,
                            )
                        }
                        if (qualityEvidence.degradedCount >= TunnelQualityPolicy.RequiredDegradedEvidence && qualityTriggerSource == null) {
                            qualityTriggerSource = "probe"
                        }
                    }
                }
                if (probe.dnsOutcome != null) {
                    recoveryDiagnosticLog.verbose(
                        "monitor.dnsprobe.outcome",
                        "outcome" to probe.dnsOutcome,
                        "latencyMs" to probe.dnsLatencyMs,
                        "consecutiveFailures" to consecutiveFailures,
                    )
                }

                healthRepository.recordPassiveSuccess(endpoint.id, activeNetworkKey, probe.latencyMs)
                val qualityTrigger = qualityTriggerSource
                if (!ephemeralTunnel) {
                    val qualityEpisodeActive = qualityEvidence.degradedCount > 0
                    if (qualityTrigger == null && !qualityEpisodeActive) {
                        availabilityReporter.recordPassiveVerification(
                            endpoint,
                            if (passiveEvidenceOnly) {
                                AvailabilityReporter.PassiveOutcome.TrafficProven
                            } else {
                                AvailabilityReporter.PassiveOutcome.ProbeSucceeded
                            },
                        )
                    } else {
                        // A direct-attributed quality episode is negative evidence
                        // from its first confirmed sample until healthy/network-
                        // limited evidence closes it, not only at the failover tick.
                        // That is exactly the degradedSeconds cohort distinction
                        // the availability clock already owns; binary byte movement
                        // must not flip the clock back to verified in between.
                        availabilityReporter.recordPassiveVerification(endpoint, AvailabilityReporter.PassiveOutcome.Failed)
                    }
                }
                if (qualityTrigger != null) {
                    throughputQualityTriggerPending = false
                    if (qualityTrigger == "probe") {
                        // Success is written first so one event cannot be read as
                        // a hard tunnel failure; the quality failure immediately
                        // after it is the time-bounded anti-reselection memory.
                        healthRepository.recordPassiveFailure(endpoint.id, activeNetworkKey, ConnectFailureClass.TunnelQuality)
                    }
                    consecutiveFailures = 0
                    stateMachine.degraded(
                        endpoint.id,
                        localizedEndpointTitle(endpoint),
                        text(R.string.status_connection_degraded),
                    )
                    publishState()
                    recoveryDiagnosticLog.basic(
                        "monitor.quality.degraded",
                        "routeId" to endpoint.routeId,
                        "routeClass" to endpoint.routeClass,
                        "protocol" to endpoint.protocol,
                        "source" to qualityTrigger,
                        "latencyMs" to qualityProbeLatencyMs,
                        "baselineMs" to qualityBaselineMs,
                        "directReferenceMs" to qualityReferenceLatencyMs,
                        "degradedEvidence" to qualityEvidence.degradedCount,
                    )
                    if (!reconnect(
                            endpoint,
                            text(R.string.status_reconnecting),
                            reason = "quality-degraded",
                            ignoreCurrentStickiness = true,
                        )
                    ) {
                        return
                    }
                    continue
                }

                val verifySuccessNow = SystemClock.elapsedRealtime()
                if (verifySuccessNow - lastVerifySuccessLogAtMs >= VerifySuccessLogIntervalMs) {
                    lastVerifySuccessLogAtMs = verifySuccessNow
                    recoveryDiagnosticLog.verbose(
                        "monitor.verify.success",
                        "source" to if (passiveEvidenceOnly) "passive" else "probe",
                        "latencyMs" to probe.latencyMs,
                        "dnsLatencyMs" to probe.dnsLatencyMs,
                    )
                }
                if (consecutiveFailures > 0) {
                    stateMachine.connected(
                        endpoint.id,
                        System.currentTimeMillis() / 1000L,
                        localizedEndpointTitle(endpoint),
                    )
                    publishState()
                }
                consecutiveFailures = 0
                firstVerifyFailureAtMs = null
                consecutiveSuccesses++
                val target = recoveryTarget(endpoint)
                if (target != null && !reconnect(
                        endpoint,
                        text(R.string.status_returning_primary),
                        reason = "recovery-primary",
                        pinnedEndpointId = target.id,
                    )
                ) {
                    return
                }
                if (endpoint.protocol == TransportProtocol.AmneziaWg &&
                    !probeDirectRuReachability(endpoint, nightSaverNow)
                ) {
                    return
                }
                continue
            }

            val failureClass = if (engineRunning) {
                ConnectFailureClass.TunnelVerification
            } else {
                ConnectFailureClass.EngineCrash
            }
            healthRepository.recordPassiveFailure(endpoint.id, activeNetworkKey, failureClass)
            if (!ephemeralTunnel) {
                availabilityReporter.recordPassiveVerification(endpoint, AvailabilityReporter.PassiveOutcome.Failed)
            }
            consecutiveFailures++
            if (consecutiveFailures == 1) firstVerifyFailureAtMs = SystemClock.elapsedRealtime()
            consecutiveSuccesses = 0
            // Basic, not verbose: a verification failure is exactly the moment
            // an exported log must explain, and verbose is off by default.
            if (probe.dnsOutcome != null) {
                val dnsEventFields = arrayOf(
                    "outcome" to probe.dnsOutcome,
                    "latencyMs" to probe.dnsLatencyMs,
                    "consecutiveFailures" to consecutiveFailures,
                )
                if (probe.failureLayer == TunnelTrafficVerifier.FailureLayer.Dns) {
                    recoveryDiagnosticLog.basic("monitor.dnsprobe.outcome", *dnsEventFields)
                } else {
                    recoveryDiagnosticLog.verbose("monitor.dnsprobe.outcome", *dnsEventFields)
                }
            }
            recoveryDiagnosticLog.basic(
                "monitor.verify.failure",
                "failureClass" to failureClass,
                "failureLayer" to probe.failureLayer,
                "consecutiveFailures" to consecutiveFailures,
                "engineRunning" to engineRunning,
            )
            if (!ReconnectPolicy.shouldReconnect(consecutiveFailures)) {
                stateMachine.degraded(
                    endpoint.id,
                    localizedEndpointTitle(endpoint),
                    text(R.string.status_connection_degraded),
                )
                publishState()
                continue
            }

            consecutiveFailures = 0
            // A tunnel declared dead while its fresh path is still inside the
            // early-death window is connect-grade evidence, not a weak passive
            // tick: the one-shot connect verification only proved the
            // handshake, and behavioral shaping freezes the flow right after.
            // The mark is recorded as a connect-attempt failure so selection
            // cannot keep treating that path as verified, and enough distinct
            // primary paths marked this way escalate the sweep to the reserve.
            // Engine crashes are engine-local evidence and never mark the path.
            val firstFailedAtMs = firstVerifyFailureAtMs
            firstVerifyFailureAtMs = null
            if (failureClass == ConnectFailureClass.TunnelVerification &&
                firstFailedAtMs != null &&
                EarlyTunnelDeathPolicy.isEarlyDeath(firstFailedAtMs - earlyDeathWindowStartMs)
            ) {
                healthRepository.recordConnectFailure(
                    endpoint.id,
                    activeNetworkKey,
                    ConnectFailureClass.EarlyTunnelDeath,
                )
                recoveryDiagnosticLog.basic(
                    "monitor.early_death",
                    "routeId" to endpoint.routeId,
                    "routeClass" to endpoint.routeClass,
                    "pathAgeMs" to firstFailedAtMs - earlyDeathWindowStartMs,
                )
            }
            reconnectRound++
            stateMachine.reconnecting(
                endpoint.id,
                localizedEndpointTitle(endpoint),
                text(R.string.status_reconnecting),
            )
            publishState()
            delay(ReconnectPolicy.backoffMs(reconnectRound))
            if (startGeneration != generation) return
            if (!reconnect(endpoint, text(R.string.status_reconnecting), reason = "verify-failure")) return
        }
    }

    /** Total connect failure is the exact "everything else failed" boundary
     *  the reserve-channel consent is contextual to: when the active network is
     *  Russian/unknown-country and the subscription carries vkturn terminator
     *  material (the server publishes it only for the explicit role grant) but
     *  no valid consent exists, the user must decide — in the foreground dialog
     *  when the app is open, otherwise through the high-priority notification.
     *  Ephemeral measurement tunnels never prompt: they are not the user's connectivity. */
    private fun maybePromptVkturnConsent() {
        if (ephemeralTunnel) return
        val networkEligible = EndpointSelectionPolicy.vkturnReserveEligibleOnNetwork(
            networkIdentityProvider.currentNetworkKey(),
        )
        if (!networkEligible) {
            return
        }
        val now = System.currentTimeMillis()
        val snapshot = runCatching { EncryptedSubscriptionStore(applicationContext).load() }.getOrNull()
        val shouldPrompt = ing.plexus.vpn.core.control.VkturnConsentPolicy.shouldPromptForConsent(
            gocorePresent = VkturnRuntime.gocorePresent,
            metadataPresent = snapshot?.vkturn != null,
            consentValidNow = settingsStore.vkturnConsentValid(now),
            declineCooldownActiveNow = settingsStore.vkturnConsentDeclineCooldownActive(now),
        )
        if (!shouldPrompt) return
        settingsStore.markVkturnConsentPending(now)
        VkturnConsentNotifier(applicationContext).postConsentNeeded()
        DiagnosticLog(applicationContext).basic("vkturn.consent.prompted")
    }

    /** Debounced availability upload trigger. Concurrent triggers collapse into
     *  one job; everything else — backoff, batching, failure accounting — is
     *  the reporter's own state. */
    private fun scheduleAvailabilityFlush(delayMs: Long) {
        if (!availabilityReporter.enabled) return
        if (availabilityFlushJob?.isActive == true) return
        availabilityFlushJob = serviceScope.launch {
            if (delayMs > 0) delay(delayMs)
            availabilityReporter.flush(BuildConfig.VERSION_NAME)
        }
    }

    /** A working tunnel — on any transport — settles the reserve decision:
     *  the pending prompt and its notification would outlive their meaning. */
    private fun clearVkturnConsentPrompt() {
        if (settingsStore.vkturnConsentPendingSinceMs() <= 0L) return
        settingsStore.clearVkturnConsentPending()
        VkturnConsentNotifier(applicationContext).cancel()
    }

    private fun finishConnectFailure(
        result: ConnectRunResult.Failure,
        startGeneration: Int,
        wedgedConnectCleanup: Boolean = false,
    ) {
        if (startGeneration != generation) return
        connectedEndpoint = null
        val endpoint = result.endpoint
        endpointId = endpoint?.id
        val preserveBlackhole = tunnel != null && settingsStore.killSwitchEnabled()
        if (preserveBlackhole) {
            if (!wedgedConnectCleanup) runCatching { engine.stop() }
            blackholeActive = true
            refreshForegroundNotification()
        } else if (wedgedConnectCleanup) {
            closeInterfaceAfterWedgedConnect()
        } else {
            closeTunnel()
        }
        val errorCode = when (result.failureClass) {
            ConnectFailureClass.ConfigInvalid -> TunnelErrorCodes.EndpointConfigInvalid
            ConnectFailureClass.VpnInterface -> TunnelErrorCodes.VpnEstablishFailed
            ConnectFailureClass.EngineCrash -> TunnelErrorCodes.EngineStartFailed
            ConnectFailureClass.TunnelVerification -> TunnelErrorCodes.TrafficCheckFailed
            else -> TunnelErrorCodes.ConnectFailed
        }
        val title = endpoint?.let(::localizedEndpointTitle)
        val detail = endpoint?.let {
            text(R.string.status_endpoint_failed, title, failureDescription(result.failureClass))
        }
        stateMachine.failed(endpoint?.id, errorCode, title, result.failureClass, detail)
        clearSessionStats()
        maybePromptVkturnConsent()
        publishState()
        VpnReliabilityController.markConnectFailure(applicationContext)
        if (!preserveBlackhole) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun finishNoEndpoints(startGeneration: Int) {
        if (startGeneration != generation) return
        availabilityReporter.endUsage()
        connectedEndpoint = null
        // No-endpoints is a failure boundary exactly like total connect
        // failure: with the soft kill switch enabled, replacing the existing
        // blackhole by direct physical routing would leak applications during
        // recovery. Keep the interface until a later successful start or an
        // explicit disconnect; without kill switch the historical fail-open
        // close remains unchanged.
        val preserveBlackhole = tunnel != null && settingsStore.killSwitchEnabled()
        if (preserveBlackhole) {
            runCatching { engine.stop() }
            blackholeActive = true
            refreshForegroundNotification()
        } else {
            closeTunnel()
        }
        stateMachine.failed(endpointId, TunnelErrorCodes.NoEndpoints)
        clearSessionStats()
        publishState()
        VpnReliabilityController.markConnectFailure(applicationContext)
        if (!preserveBlackhole) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun text(resourceId: Int, vararg args: Any?): String =
        localizedContext().getString(resourceId, *args)

    private fun localizedContext(): Context {
        val languageTag = VpnSettingsStore.languageTag(applicationContext) ?: return this
        val locale = Locale.forLanguageTag(languageTag)
        val configuration = Configuration(applicationContext.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return createConfigurationContext(configuration)
    }

    private fun failureDescription(failureClass: ConnectFailureClass): String = text(
        when (failureClass) {
            ConnectFailureClass.ConnectRefused -> R.string.failure_connect_refused
            ConnectFailureClass.ConnectTimeout -> R.string.failure_connect_timeout
            ConnectFailureClass.NetworkUnreachable -> R.string.failure_network_unreachable
            ConnectFailureClass.TlsHandshake -> R.string.failure_tls_handshake
            ConnectFailureClass.TunnelVerification -> R.string.failure_tunnel_verification
            ConnectFailureClass.TunnelQuality -> R.string.failure_tunnel_verification
            ConnectFailureClass.EarlyTunnelDeath -> R.string.failure_tunnel_verification
            ConnectFailureClass.EngineCrash -> R.string.failure_engine_crash
            ConnectFailureClass.ConfigInvalid -> R.string.failure_config_invalid
            ConnectFailureClass.VpnInterface -> R.string.failure_vpn_interface
            ConnectFailureClass.Cancelled -> R.string.failure_cancelled
            ConnectFailureClass.Unknown -> R.string.failure_unknown
        },
    )

    private fun localizedEndpointTitle(endpoint: Endpoint): String = when (endpoint.title.lowercase()) {
        "finland" -> text(R.string.endpoint_finland)
        "germany" -> text(R.string.endpoint_germany)
        "russia" -> text(R.string.endpoint_russia)
        "helsinki" -> text(R.string.endpoint_helsinki)
        "frankfurt" -> text(R.string.endpoint_frankfurt)
        "nuremberg" -> text(R.string.endpoint_nuremberg)
        "moscow" -> text(R.string.endpoint_moscow)
        else -> endpoint.title
    }

    /** App-inclusion mode can leave this service itself outside the tun
     * (the user picker deliberately cannot include the VPN package, issue #182).
     * An unprotected probe socket then measures the physical network, not the
     * tunnel. The canary is skipped in that contour rather than producing a
     * false same-path verdict; ordinary/exclusion shapes keep the own-package
     * traffic inside the interface. */
    private fun dnsCanaryFollowsTunnelPath(): Boolean {
        if (!settingsStore.splitTunnelAppsEnabled()) return true
        if (nightSaverController.activeNow() && settingsStore.nightSaverTrafficLimitEnabled()) return true
        if (settingsStore.splitTunnelAppsMode() != SplitTunnelMode.Include) return true
        return settingsStore.splitTunnelInclusions().isEmpty()
    }

    private fun applySplitTunneling(builder: Builder) {
        if (!settingsStore.splitTunnelAppsEnabled()) return
        // While the night restriction is active the tunnel must capture the
        // disallowed apps before xray can blackhole them. Split-tunnel
        // exclusions therefore apply again only after the normal daytime
        // policy is restored.
        if (nightSaverController.activeNow() && settingsStore.nightSaverTrafficLimitEnabled()) return
        when (settingsStore.splitTunnelAppsMode()) {
            SplitTunnelMode.Exclude -> settingsStore.splitTunnelExclusions().forEach { packageName ->
                runCatching { builder.addDisallowedApplication(packageName) }
            }
            SplitTunnelMode.Include -> settingsStore.splitTunnelInclusions().forEach { packageName ->
                runCatching { builder.addAllowedApplication(packageName) }
            }
        }
    }

    /** Owner UIDs of the inclusion app list. Android's allowed-application
     * filter decides which packets enter the tunnel; this xray rule then keeps
     * those apps on the proxy before inclusion domain rules and the terminal
     * direct catch-all, so app-only inclusion cannot be inverted into direct
     * traffic by the domain catch-all. */
    private fun currentSplitTunnelProxiedProcessUids(): Set<Int> {
        // The pin is only needed when a terminal direct catch-all exists at
        // all — that rule is present exactly when the domains contour runs in
        // inclusion mode. Without it the default xray direction already
        // proxies everything inside the tunnel.
        if (!settingsStore.splitTunnelAppsEnabled()) return emptySet()
        if (settingsStore.splitTunnelAppsMode() != SplitTunnelMode.Include) return emptySet()
        if (!settingsStore.splitTunnelDomainsEnabled()) return emptySet()
        if (settingsStore.splitTunnelDomainsMode() != SplitTunnelMode.Include) return emptySet()
        if (nightSaverController.activeNow() && settingsStore.nightSaverTrafficLimitEnabled()) return emptySet()
        val includedPackages = settingsStore.splitTunnelInclusions()
        if (includedPackages.isEmpty()) return emptySet()
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            packageManager.queryIntentActivities(launchIntent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .filter { it.packageName in includedPackages }
                .map { it.uid }
                .toSet()
        }.getOrDefault(emptySet())
    }

    /** Physical-network transitions can invalidate the interface shape while
     *  IPv4 tunnel evidence keeps passing — the 2026-12-17 blackout class.
     *  Connectivity callbacks are debounced because a cellular<->wifi handover
     *  flaps several events within seconds, and the evaluation re-samples the
     *  capability live rather than trusting whichever event arrived last. */
    private fun scheduleNetworkShapeEvaluation() {
        if (tunnel == null) return
        mainHandler.removeCallbacks(networkShapeEvaluationRunnable)
        mainHandler.postDelayed(networkShapeEvaluationRunnable, NetworkShapeEvaluationDebounceMs)
    }

    private fun evaluateNetworkShapeTransition() {
        if (tunnel == null || connectedEndpoint == null || connectInFlight) return
        val candidates = underlyingNetworkCandidates()
        val now = SystemClock.elapsedRealtime()
        val hadPendingMismatch = networkShapeRebuildPolicy.pendingMismatchKind != null
        val decision = networkShapeRebuildPolicy.evaluate(
            interfaceIpv6Enabled = interfaceIpv6Enabled,
            candidates = candidates,
            nowMs = now,
            lastRebuildAtMs = lastShapeRebuildAtMs,
        )
        if (!decision.evidenceUsable) return
        val mismatchKind = decision.mismatchKind
        if (mismatchKind == null) {
            if (hadPendingMismatch) DiagnosticLog(applicationContext).verbose("network.shape.stabilized")
            return
        }
        val kind = when (mismatchKind) {
            NetworkShapeRebuildPolicy.MismatchKind.OveradvertisedIpv6 -> "overadvertised"
            NetworkShapeRebuildPolicy.MismatchKind.MissingIpv6 -> "missing"
        }
        if (decision.evaluations == 1) {
            if (mismatchKind == NetworkShapeRebuildPolicy.MismatchKind.MissingIpv6) {
                DiagnosticLog(applicationContext).verbose("network.shape.ignored", "kind" to kind)
            } else {
                DiagnosticLog(applicationContext).verbose(
                    "network.shape.pending",
                    "interfaceIpv6" to interfaceIpv6Enabled,
                    "networkIpv6" to UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates),
                    "kind" to kind,
                )
            }
        }
        if (!decision.rebuildRequired) {
            // MissingIpv6 is a terminal ignored state: it never rebuilds, so it
            // must not reschedule itself — connectivity callbacks re-evaluate it.
            if (mismatchKind == NetworkShapeRebuildPolicy.MismatchKind.OveradvertisedIpv6) {
                scheduleNetworkShapeEvaluation()
            }
            return
        }
        lastShapeRebuildAtMs = now
        networkShapeRebuildPolicy.reset()
        DiagnosticLog(applicationContext).basic(
            "network.shape.mismatch",
            "interfaceIpv6" to interfaceIpv6Enabled,
            "networkIpv6" to UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates),
            "kind" to kind,
            "evaluations" to decision.evaluations,
            "persistMs" to now - (decision.pendingSinceMs ?: now),
        )
        scheduleShapeRebuildRestart()
    }

    private fun scheduleNightSaverSettingsRestart() {
        cachedNightBlockedProcessUids = null
        if (tunnel == null) return
        if (appliedNightSaverActive || nightSaverController.activeNow()) scheduleSplitTunnelRestart()
    }

    private fun scheduleRestartIfNightSaverStateChanged() {
        if (tunnel == null) return
        if (nightSaverController.activeNow() != appliedNightSaverActive) scheduleSplitTunnelRestart()
    }

    private fun currentNightBlockedProcessUids(): Set<Int> {
        val active = nightSaverController.activeNow()
        appliedNightSaverActive = active
        if (!active) {
            cachedNightBlockedProcessUids = null
            return emptySet()
        }
        return cachedNightBlockedProcessUids ?: nightSaverController.blockedProcessUids().also {
            cachedNightBlockedProcessUids = it
        }
    }

    private fun scheduleShapeRebuildRestart() {
        splitTunnelRestartPinnedEndpointId = connectedEndpoint?.id
        scheduleSplitTunnelRestart()
    }

    private fun scheduleSplitTunnelRestart() {
        if (tunnel == null) return
        mainHandler.removeCallbacks(splitTunnelRestartRunnable)
        mainHandler.postDelayed(splitTunnelRestartRunnable, SplitTunnelRestartDebounceMs)
    }

    private fun stopTunnel() {
        availabilityReporter.endUsage()
        generation++
        connectJob?.cancel()
        connectedEndpoint = null
        closeTunnelAvoidingWedgedImplementation()
        TunnelStateBus.publishVerificationLatency(null)
        stateMachine.stopped(endpointId, stateMachine.snapshot.endpointTitle)
        clearSessionStats()
        publishState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Outer byte counters of this process — encrypted tunnel traffic included.
     * Unsupported devices answer -1 and the caller falls back to active probing,
     * so the passive path can never silently blind the monitor. */
    private fun trafficBytes(): Long {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        if (rx == android.net.TrafficStats.UNSUPPORTED.toLong() || tx == android.net.TrafficStats.UNSUPPORTED.toLong()) return -1L
        return rx + tx
    }

    private fun publishSessionStats() {
        val nowElapsedMs = SystemClock.elapsedRealtime()
        synchronized(notificationStatsLock) {
            notificationSessionCounter += 1L
            activeNotificationSession = ActiveNotificationSession(
                id = notificationSessionCounter,
                startedAtElapsedMs = nowElapsedMs,
                metricsPort = trafficMetricsPort.takeIf { it > 0 },
            )
            latestNotificationStats = null
        }
        TunnelStateBus.publishSessionStatsBaseline(
            TunnelSessionStatsBaseline(
                startedAtElapsedRealtimeSeconds = nowElapsedMs / 1000L,
                metricsPort = trafficMetricsPort.takeIf { it > 0 },
            ),
        )
        startNotificationStatsLoop()
        notificationRefreshSignal.trySend(Unit)
    }

    private fun clearSessionStats() {
        synchronized(notificationStatsLock) {
            activeNotificationSession = null
            latestNotificationStats = null
        }
        TunnelStateBus.publishSessionStatsBaseline(null)
        notificationRefreshSignal.trySend(Unit)
    }

    private fun startNotificationStatsLoop() {
        if (notificationJob?.isActive == true) return
        notificationJob = serviceScope.launch {
            var trackerSessionId = -1L
            var tracker: VpnNotificationStatsTracker? = null
            while (isActive) {
                val session = synchronized(notificationStatsLock) { activeNotificationSession }
                if (session == null) {
                    notificationRefreshSignal.receive()
                    continue
                }
                val activeTracker = tracker?.takeIf { trackerSessionId == session.id }
                    ?: VpnNotificationStatsTracker(session.startedAtElapsedMs).also {
                        tracker = it
                        trackerSessionId = session.id
                    }
                val counters = session.metricsPort?.let { port ->
                    withContext(Dispatchers.IO) {
                        runCatching { XrayOutboundMetrics.fetch(port) }.getOrNull()
                    }
                }
                val sample = activeTracker.sample(counters, SystemClock.elapsedRealtime())
                val sessionStillActive = synchronized(notificationStatsLock) {
                    if (activeNotificationSession?.id == session.id) {
                        latestNotificationStats = sample
                        true
                    } else {
                        false
                    }
                }
                if (!sessionStillActive) continue
                refreshForegroundNotification()
                val updateDelayMs = if (screenInteractive) {
                    NotificationInteractiveUpdateMs
                } else {
                    NotificationBackgroundUpdateMs
                }
                withTimeoutOrNull(updateDelayMs) {
                    notificationRefreshSignal.receive()
                }
            }
        }
    }

    private fun stopVkturnSessionLocked() {
        runCatching { vkturnSession?.stop() }
        vkturnSession = null
        vkturnSessionOwnerGeneration = 0L
    }

    /** The probe-selected bootstrap resolver for the current network, or null
     * when every candidate is filtered — callers then keep the historical
     * default, so selection can never make connectivity worse than before.
     * Runs the probe at most once per network attachment. */
    private fun bootstrapDnsServer(): String? {
        val key = activeNetworkKey ?: return null
        bootstrapDnsSelection?.let { (cachedKey, cached) ->
            if (cachedKey == key) return cached
        }
        val selected = bootstrapDnsSelector.select(
            BootstrapDnsProbeTimeoutMs,
            protectSocket = { socket -> protect(socket) },
            protectDatagram = { socket -> protect(socket) },
        )
        bootstrapDnsSelection = key to selected
        DiagnosticLog(applicationContext).verbose(
            "dns.bootstrap.select",
            "networkKey" to key,
            "selected" to (selected ?: "default-fallback"),
        )
        return selected
    }

    private fun closeTunnel() {
        synchronized(tunnelLock) {
            runCatching { engine.stop() }
            stopVkturnSessionLocked()
            closeInterfaceLocked()
        }
    }

    private fun closeTunnelAvoidingWedgedImplementation() {
        if (connectImplementationWedged) closeInterfaceAfterWedgedConnect() else closeTunnel()
    }

    /** Generation-scoped variant for late cleanup inside one connect attempt.
     * A replacement connect may already own the interface/runtime when a wedged
     * predecessor resumes; unconditional cleanup would tear down that recovery. */
    private fun closeTunnelOwnedByGeneration(ownerGeneration: Long) {
        engine.stopIfOwnerNotSuperseded(ownerGeneration)
        synchronized(tunnelLock) {
            if (vkturnSessionOwnerGeneration <= ownerGeneration) stopVkturnSessionLocked()
            if (tunnelOwnerGeneration <= ownerGeneration) closeInterfaceLocked()
        }
    }

    private fun closeInterfaceLocked() {
        runCatching { tunnel?.close() }
        tunnel = null
        tunnelOwnerGeneration = 0L
        activeTunDnsServer = null
        interfaceShapeKey = null
        interfaceIpv6Enabled = false
    }

    /** Emergency cleanup for a connect whose implementation stopped answering.
     * tunnelLock may be owned by that very wedged establish/start call, so the
     * watchdog path deliberately touches only the process-local descriptor and
     * leaves engine/runtime teardown to the cancelled connect if the blocking
     * call ever returns; the next start performs the normal serialized stop. */
    private fun closeInterfaceAfterWedgedConnect() {
        val descriptor = tunnel
        tunnel = null
        tunnelOwnerGeneration = 0L
        runCatching { descriptor?.close() }
        activeTunDnsServer = null
        interfaceShapeKey = null
        interfaceIpv6Enabled = false
    }

    private fun publishStoppedIfTunnelInFlight() {
        val inFlight = when (stateMachine.snapshot.phase) {
            ConnectionPhase.Selecting,
            ConnectionPhase.Connecting,
            ConnectionPhase.Connected,
            ConnectionPhase.Degraded,
            ConnectionPhase.Reconnecting,
            -> true
            else -> false
        }
        if (!inFlight) return
        connectedEndpoint = null
        TunnelStateBus.publishVerificationLatency(null)
        stateMachine.stopped(endpointId, stateMachine.snapshot.endpointTitle)
        publishState()
    }

    private fun publishState() {
        TunnelStateBus.publish(stateMachine.snapshot)
        val activeTunnelPhase = when (stateMachine.snapshot.phase) {
            ConnectionPhase.Selecting,
            ConnectionPhase.Connecting,
            ConnectionPhase.Connected,
            ConnectionPhase.Degraded,
            ConnectionPhase.Reconnecting,
            ConnectionPhase.Error,
            -> true
            else -> false
        }
        val hasNotificationSession = synchronized(notificationStatsLock) { activeNotificationSession != null }
        if (hasNotificationSession || blackholeActive || activeTunnelPhase) {
            refreshForegroundNotification()
        }
    }

    private data class PreparedDnsFilter(
        val config: DnsFilterConfig,
        val assetDirectory: String?,
    )

    /** Filtering is additive protection, never a connectivity dependency.
     * A missing or corrupt artifact therefore compiles the same tunnel shape
     * as the disabled setting; the sanitized diagnostic event carries only the
     * failure class, never list contents. */
    private fun prepareDnsFilter(): PreparedDnsFilter {
        val settings = if (BuildConfig.FLAVOR == "full") {
            settingsStore.dnsFilterConfig()
        } else {
            DnsFilterConfig(enabled = false)
        }
        if (!settings.enabled) return PreparedDnsFilter(settings, assetDirectory = null)
        val prepared = runCatching { dnsFilterArtifactStore.prepare() }.getOrNull()
        if (prepared == null) {
            DiagnosticLog(applicationContext).basic("dnsfilter.artifact.unavailable")
            return PreparedDnsFilter(settings.copy(enabled = false), assetDirectory = null)
        }
        return PreparedDnsFilter(settings, prepared.assetDirectory.absolutePath)
    }

    private enum class AttemptStage { Preflight, Start, Verify }

    private inner class AndroidTunnelOperations(
        private val bypassDomains: List<String>,
        private val splitTunnelMode: SplitTunnelMode,
        private val connectGeneration: Long,
    ) : TunnelOperations {
        /** Wall time of each stage keyed by endpoint id rather than one
         * last-attempt slot because the preflight race measures several
         * endpoints concurrently. Read by the progress handler when an attempt
         * outcome is published into `connect.attempt` diagnostics. */
        private val stageDurations = ConcurrentHashMap<String, AttemptStageDurations>()

        fun stageDurationsFor(endpointId: String): AttemptStageDurations? = stageDurations[endpointId]

        private suspend fun timedStage(
            endpointId: String,
            stage: AttemptStage,
            block: suspend () -> StageResult,
        ): StageResult {
            val started = System.nanoTime()
            return try {
                block()
            } finally {
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                val durations = stageDurations.getOrPut(endpointId) { AttemptStageDurations() }
                when (stage) {
                    AttemptStage.Preflight -> durations.preflightMs = elapsedMs
                    AttemptStage.Start -> durations.startMs = elapsedMs
                    AttemptStage.Verify -> durations.verifyMs = elapsedMs
                }
            }
        }

        override suspend fun preflightConnect(endpoint: Endpoint, timeoutMs: Long): StageResult =
            timedStage(endpoint.id, AttemptStage.Preflight) {
                withContext(Dispatchers.IO) {
                    // There is no meaningful direct TCP probe of a relayed vkturn
                    // path — the connect itself is the evidence.
                    if (endpoint.protocol == TransportProtocol.AmneziaWg) {
                        return@withContext StageResult(true)
                    }
                    if (endpoint.server.isBlank() || endpoint.port !in 1..65535) {
                        return@withContext StageResult(false, ConnectFailureClass.ConfigInvalid)
                    }
                    val probeSocket = AtomicReference<Socket>()
                    probeWithHardBudget(
                        timeoutMs = timeoutMs,
                        threadName = "tunnel-preflight-hard-budget",
                        probeKind = "preflight",
                        fallback = StageResult(false, ConnectFailureClass.ConnectTimeout),
                        onTimeout = { runCatching { probeSocket.get()?.close() } },
                    ) {
                        var socket: Socket? = null
                        try {
                            socket = Socket()
                            probeSocket.set(socket)
                            if (tunnel != null) protectTcpSocketBeforeConnect(socket) { protect(it) }
                            socket.connect(InetSocketAddress(endpoint.server, endpoint.port), timeoutMs.toInt())
                            StageResult(true)
                        } catch (error: Throwable) {
                            StageResult(false, classifyNetworkFailure(error))
                        } finally {
                            runCatching { socket?.close() }
                        }
                    }
                }
            }

        override suspend fun startTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult =
            timedStage(endpoint.id, AttemptStage.Start) {
                withContext(Dispatchers.IO) {
                    if (endpoint.protocol == TransportProtocol.AmneziaWg) {
                        return@withContext startVkturnTunnel(endpoint)
                    }
                    val dnsFilter = prepareDnsFilter()
                    val clientConfigResult = runCatching {
                        XrayConfigCompiler.clientConfig(
                            endpoint,
                            bypassDomains,
                            splitTunnelMode = splitTunnelMode,
                            dnsFilter = dnsFilter.config,
                        )
                    }
                    if (clientConfigResult.isFailure) {
                        return@withContext StageResult(false, ConnectFailureClass.ConfigInvalid)
                    }
                    startEngineWithInterface(endpoint, clientConfigResult.getOrThrow(), dnsFilter.assetDirectory)
                }
            }

        override suspend fun verifyTunnel(endpoint: Endpoint, timeoutMs: Long): StageResult =
            timedStage(endpoint.id, AttemptStage.Verify) {
                withContext(Dispatchers.IO) {
                    val dnsServer = activeTunDnsServer.takeIf { dnsCanaryFollowsTunnelPath() }
                    val result = verifyWithHardBudget(timeoutMs, dnsServer)
                    if (result.success && result.httpStatus != null) {
                        // Credential-free verification evidence only: no subscription URL,
                        // endpoint address, peer id, config or response body.
                        if (debugLogging) Log.i(ProofLogTag, "verification_https_status=${result.httpStatus}")
                    } else if (!result.success) {
                        if (debugLogging) Log.i(ProofLogTag, "verification_https_error")
                    }
                    StageResult(result.success, if (result.success) null else ConnectFailureClass.TunnelVerification, result.latencyMs)
                }
            }

        private fun verifyWithHardBudget(timeoutMs: Long, dnsServer: String?): TunnelTrafficVerifier.Result =
            probeWithHardBudget(
                timeoutMs = timeoutMs,
                threadName = "tunnel-verify-hard-budget",
                probeKind = "verify",
                fallback = TunnelTrafficVerifier.Result(false),
            ) {
                verifier.verify(timeoutMs, attempts = 2, dnsServer = dnsServer)
            }

        /** Platform DNS resolution can outlive every socket timeout on a
         * silently filtered network. Preflight and verification probes are
         * read-only, unlike engine start/stop, so their workers may safely be
         * abandoned after one grace interval; the attempt then fails over
         * instead of turning one blackholed resolver path into minutes of
         * time-to-first-outcome. */
        private fun <T> probeWithHardBudget(
            timeoutMs: Long,
            threadName: String,
            probeKind: String,
            fallback: T,
            onTimeout: () -> Unit = {},
            block: () -> T,
        ): T = ProbeHardBudget.run(
            timeoutMs = timeoutMs,
            graceMs = ProbeHardBudgetGraceMs,
            threadName = threadName,
            fallback = fallback,
            onTimeout = onTimeout,
            onAbandoned = {
                DiagnosticLog(applicationContext).basic(
                    "connect.probe.abandoned",
                    "probe" to probeKind,
                    "timeoutMs" to timeoutMs,
                )
            },
            block = block,
        )

        override suspend fun teardownTunnel() {
            val flushPort = synchronized(trafficMetricsLock) {
                if (trafficMetricsOwnerGeneration <= connectGeneration) {
                    val port = trafficMetricsPort
                    trafficMetricsPort = 0
                    trafficMetricsOwnerGeneration = 0L
                    port
                } else {
                    0
                }
            }
            if (flushPort > 0) {
                withContext(Dispatchers.IO) {
                    runCatching { trafficSampler?.sampleOnce(flushPort, System.currentTimeMillis() / 1000L) }
                }
            }
            if (settingsStore.killSwitchEnabled()) {
                engine.stopIfOwnerNotSuperseded(connectGeneration)
                synchronized(tunnelLock) {
                    if (vkturnSessionOwnerGeneration <= connectGeneration) stopVkturnSessionLocked()
                }
            } else {
                closeTunnelOwnedByGeneration(connectGeneration)
            }
            clearConnectImplementationWedged(connectGeneration)
        }

        /** vkturn is a uniform tunnel start: the shim + awg-socks daemon comes
         *  up first, then xray starts exactly like any other transport with the
         *  vkturn-compiled config routing default traffic into the daemon's
         *  loopback socks port. */
        private suspend fun startVkturnTunnel(endpoint: Endpoint): StageResult {
            val session = try {
                VkturnRuntime.startSession(
                    context = applicationContext,
                    protect = { fd -> protect(fd) },
                    diagnosticLog = DiagnosticLog(applicationContext),
                    debugLogging = debugLogging,
                    carrier = when (TransportFailoverPolicy.vkturnCarrierSuffix(endpoint.id)) {
                        "directudp" -> VkturnShimConfig.VkturnCarrier.DirectUdp
                        else -> VkturnShimConfig.VkturnCarrier.Turn
                    },
                )
            } catch (failure: VkturnConnectException) {
                return StageResult(false, failure.failureClass)
            } catch (failure: Throwable) {
                return StageResult(false, ConnectFailureClass.EngineCrash)
            }
            var sessionReleased = false
            try {
                currentCoroutineContext().ensureActive()
                val dnsFilter = prepareDnsFilter()
                val clientConfig = runCatching {
                    XrayConfigCompiler.vkturnClientConfig(
                        endpoint = endpoint,
                        socksPort = session.socksPort,
                        bypassDomains = bypassDomains,
                        suppressBypass = directReachabilityRepository.bypassSuppressed(activeNetworkKey),
                        splitTunnelMode = splitTunnelMode,
                        dnsFilter = dnsFilter.config,
                    )
                }.getOrElse {
                    runCatching { session.stop() }
                    sessionReleased = true
                    return StageResult(false, ConnectFailureClass.ConfigInvalid)
                }
                val result = startEngineWithInterface(endpoint, clientConfig, dnsFilter.assetDirectory)
                if (result.success) {
                    synchronized(tunnelLock) {
                        vkturnSession?.stop()
                        vkturnSession = session
                        vkturnSessionOwnerGeneration = connectGeneration
                    }
                    sessionReleased = true
                } else {
                    runCatching { session.stop() }
                    sessionReleased = true
                }
                return result
            } catch (cancelled: CancellationException) {
                if (!sessionReleased) runCatching { session.stop() }
                throw cancelled
            }
        }

        private suspend fun startEngineWithInterface(
            endpoint: Endpoint,
            clientConfig: String,
            dnsFilterAssetDirectory: String?,
        ): StageResult {
            val reusedBlackhole = settingsStore.killSwitchEnabled() && tunnel != null
            val connectContext = currentCoroutineContext()
            val first = runCatching {
                synchronized(tunnelLock) {
                    if (vkturnSessionOwnerGeneration <= connectGeneration) stopVkturnSessionLocked()
                }
                val established = establishInterface()
                connectContext.ensureActive()
                val metricsPort = allocateMetricsPort()
                val compiled = XrayConfigCompiler.androidTunConfig(
                    clientConfig,
                    established.fd,
                    blockedProcessUids = currentNightBlockedProcessUids(),
                    proxiedProcessUids = currentSplitTunnelProxiedProcessUids(),
                    metricsPort = metricsPort,
                    dnsFilterAssetDir = dnsFilterAssetDirectory,
                )
                engine.start(
                    EngineStartRequest(
                        engineConfigJson = compiled,
                        protectSocket = { fd -> protect(fd) },
                        bootstrapDnsServer = bootstrapDnsServer(),
                        ownerGeneration = connectGeneration,
                    ),
                )
                metricsPort
            }
            first.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            connectContext.ensureActive()
            if (first.isSuccess) {
                synchronized(trafficMetricsLock) {
                    trafficMetricsOwnerGeneration = connectGeneration
                    trafficMetricsPort = first.getOrNull() ?: 0
                }
                return StageResult(true)
            }
            if (!reusedBlackhole) {
                return StageResult(false, classifyEngineFailure(first.exceptionOrNull()))
            }

            closeTunnelOwnedByGeneration(connectGeneration)
            val second = runCatching {
                synchronized(tunnelLock) {
                    if (vkturnSessionOwnerGeneration <= connectGeneration) stopVkturnSessionLocked()
                }
                val established = establishInterface()
                connectContext.ensureActive()
                val metricsPort = allocateMetricsPort()
                val compiled = XrayConfigCompiler.androidTunConfig(
                    clientConfig,
                    established.fd,
                    blockedProcessUids = currentNightBlockedProcessUids(),
                    proxiedProcessUids = currentSplitTunnelProxiedProcessUids(),
                    metricsPort = metricsPort,
                    dnsFilterAssetDir = dnsFilterAssetDirectory,
                )
                engine.start(
                    EngineStartRequest(
                        engineConfigJson = compiled,
                        protectSocket = { fd -> protect(fd) },
                        bootstrapDnsServer = bootstrapDnsServer(),
                        ownerGeneration = connectGeneration,
                    ),
                )
                metricsPort
            }
            second.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            connectContext.ensureActive()
            if (second.isSuccess) {
                synchronized(trafficMetricsLock) {
                    trafficMetricsOwnerGeneration = connectGeneration
                    trafficMetricsPort = second.getOrNull() ?: 0
                }
                return StageResult(true)
            }
            return StageResult(false, classifyEngineFailure(second.exceptionOrNull()))
        }

        private fun establishInterface(
            mtu: Int = XrayInterfaceMtu,
            address: String = TunnelIpv4Address,
            prefixLength: Int = 32,
        ): ParcelFileDescriptor = synchronized(tunnelLock) {
            if (tunnelOwnerGeneration > connectGeneration) {
                throw CancellationException("interface owner superseded")
            }
            // Kill-switch blackhole reuse requires the live descriptor and the
            // same interface shape. The shape covers everything Builder-established
            // state depends on: mtu/address, the address-family mirror (a reused
            // ::/0 interface keeps dual-stack applications blackholed after a
            // cellular-v6 -> wifi-v4 transition even if the v4 tunnel itself
            // still verifies) and the split-tunnel/night-capture fingerprint,
            // because allowed-application filters live on the interface itself.
            val ipv6Available = underlyingHasGlobalIpv6()
            val shapeKey = interfaceShapeKey(mtu, address, prefixLength, ipv6Available)
            val reusable = tunnel != null && interfaceShapeKey == shapeKey
            if (settingsStore.killSwitchEnabled() && reusable) {
                tunnelOwnerGeneration = connectGeneration
                return@synchronized tunnel!!
            }
            val tunDnsServer = bootstrapDnsServer() ?: BootstrapDnsResolverSelector.DefaultCandidates.first()
            val builder = Builder()
                .setSession(text(R.string.app_name))
                .setMtu(mtu)
                .addAddress(address, prefixLength)
                .addDnsServer(tunDnsServer)
                .addRoute("0.0.0.0", 0)
            if (ipv6Available) {
                builder.addAddress("fd00::2", 128)
                builder.addRoute("::", 0)
            }
            applySplitTunneling(builder)
            // Replacement is fail-closed: the new interface is established
            // before the superseded descriptor closes, because the system
            // deactivates the replaced interface as part of establish() itself.
            // Closing first would turn every forced rebuild — split-tunnel
            // changes, night capture, network-transition repair — into a direct
            // physical-routing window for application traffic. If the platform
            // refuses to establish over a live interface, one close-and-retry
            // fallback keeps the rebuild possible at the cost of the window.
            var established = builder.establish()
            if (established == null && tunnel != null) {
                DiagnosticLog(applicationContext).basic("tunnel.replace.closefirst")
                closeInterfaceLocked()
                established = builder.establish()
            }
            if (established == null) throw IllegalStateException("vpn interface unavailable")
            val superseded = tunnel
            tunnel = established
            tunnelOwnerGeneration = connectGeneration
            activeTunDnsServer = tunDnsServer
            interfaceShapeKey = shapeKey
            interfaceIpv6Enabled = ipv6Available
            if (superseded != null && superseded != established) {
                runCatching { superseded.close() }
            }
            sampleSystemTunnelSwitches()
            established
        }

        /** Everything the established interface depends on, in one exact
         *  comparison key — a hash collision here would silently skip a needed
         *  rebuild. The key is process-local bookkeeping only: package names
         *  must never reach diagnostics through it. */
        private fun interfaceShapeKey(
            mtu: Int,
            address: String,
            prefixLength: Int,
            ipv6Available: Boolean,
        ): String {
            val split = when {
                !settingsStore.splitTunnelAppsEnabled() -> "off"
                nightSaverController.activeNow() && settingsStore.nightSaverTrafficLimitEnabled() -> "night-capture"
                settingsStore.splitTunnelAppsMode() == SplitTunnelMode.Exclude ->
                    "ex:" + settingsStore.splitTunnelExclusions().sorted().joinToString(",")
                else ->
                    "in:" + settingsStore.splitTunnelInclusions().sorted().joinToString(",")
            }
            return "$mtu|$address/$prefixLength|v6=$ipv6Available|$split"
        }
    }

    /** True when the physical network that will carry this tunnel's protected
     *  sockets actually routes global IPv6. The tunnel must mirror that
     *  capability exactly: advertising fd00::2 plus a ::/0 route on an
     *  IPv4-only network makes browsers prefer AAAA answers and blackhole
     *  every dual-stack bypassed destination inside xray's freedom dial,
     *  because Chromium treats the VPN interface itself as IPv6-capable and
     *  never falls back to IPv4 in time. Network selection mimics the system's
     *  default-route ordering — validated networks first, then ethernet >
     *  wifi > cellular — see [UnderlyingNetworkSelection]. */
    /** Best-effort battery-exemption probe for diagnostics. A null answer means
     *  the platform would not say, which is itself worth recording. */
    private fun batteryOptimizationExempt(): Boolean? = runCatching {
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName)
    }.getOrNull()

    /** Samples the system-level VPN switches that only answer on a live service
     *  instance. Both are published to the in-process bus for the running UI and
     *  persisted so the settings pages can still show the last observed state
     *  while the tunnel is down. Always-on transitions are journaled because
     *  enrollment state decides whether Android itself restarts the tunnel after
     *  an OEM process kill — the central evidence for restoration incidents. */
    private fun sampleSystemTunnelSwitches() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        var transitioned = false
        val lockdownNow = isLockdownEnabled
        if (lockdownNow != TunnelStateBus.hardLockdownEnabled) {
            TunnelStateBus.hardLockdownEnabled = lockdownNow
            settingsStore.setLastKnownHardLockdown(lockdownNow)
            transitioned = true
        }
        val alwaysOnNow = isAlwaysOn
        if (alwaysOnNow != TunnelStateBus.alwaysOnEnabled) {
            TunnelStateBus.alwaysOnEnabled = alwaysOnNow
            val previouslyKnown = settingsStore.lastKnownAlwaysOn()
            settingsStore.setLastKnownAlwaysOn(alwaysOnNow)
            transitioned = true
            if (previouslyKnown != alwaysOnNow) {
                DiagnosticLog(applicationContext).basic(
                    "reliability.alwayson.changed",
                    "enabled" to alwaysOnNow,
                    "lockdown" to lockdownNow,
                )
            }
        }
        if (transitioned) {
            // The bus flags are plain volatile reads for the UI collector, so a
            // silent write here would surface only whenever the next connection
            // snapshot happens to be published — on a steady tunnel that lag
            // outlives the whole enrollment round trip to the system settings.
            // Re-emitting the current snapshot re-runs the collector, which
            // re-reads the flags and refreshes the reliability rows in place.
            TunnelStateBus.lastSnapshot?.let { TunnelStateBus.publish(it) }
        }
    }

    private fun underlyingHasGlobalIpv6(): Boolean =
        UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(underlyingNetworkCandidates())

    /** Physical internet-capable networks as selection candidates. Validated
     *  state feeds the ordering because the system strongly prefers validated
     *  networks for its default route — a captive or internet-less Wi-Fi must
     *  not decide the tunnel shape while cellular actually carries the
     *  protected sockets. */
    private fun underlyingNetworkCandidates(): List<UnderlyingNetworkSelection.Candidate> {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            val transport = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    UnderlyingNetworkSelection.Transport.Ethernet
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    UnderlyingNetworkSelection.Transport.Wifi
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    UnderlyingNetworkSelection.Transport.Cellular
                else -> UnderlyingNetworkSelection.Transport.Other
            }
            val hasGlobalIpv6 = manager.getLinkProperties(network)?.linkAddresses?.any { linkAddress ->
                val address = linkAddress.address
                address is java.net.Inet6Address &&
                    !address.isLinkLocalAddress &&
                    !address.isLoopbackAddress &&
                    !address.isMulticastAddress &&
                    (address.address[0].toInt() and 0xE0) == 0x20
            } == true
            UnderlyingNetworkSelection.Candidate(
                validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                transport = transport,
                hasGlobalIpv6 = hasGlobalIpv6,
            )
        }
    }

    /** Ephemeral loopback port for the xray metrics endpoint. The socket is
     * only probed to find a free port and released immediately; the engine
     * rebinds it for the local HTTP listener. */
    private fun allocateMetricsPort(): Int {
        java.net.ServerSocket(0).use { socket ->
            socket.reuseAddress = false
            val port = socket.localPort
            // Spike-only: expose the ephemeral port for adb-side verification.
            runCatching {
                java.io.File(filesDir, "metrics-port.txt").writeText(port.toString())
            }
            return port
        }
    }

    private fun classifyNetworkFailure(error: Throwable): ConnectFailureClass = when (error) {
        is SocketTimeoutException -> ConnectFailureClass.ConnectTimeout
        is UnknownHostException, is NoRouteToHostException -> ConnectFailureClass.NetworkUnreachable
        is ConnectException -> {
            val classified = ConnectFailureClassifier.classifyMessage(error.message)
            if (classified == ConnectFailureClass.Unknown) ConnectFailureClass.ConnectRefused else classified
        }
        is SSLHandshakeException -> ConnectFailureClass.TlsHandshake
        else -> {
            val classified = ConnectFailureClassifier.classifyMessage(error.message)
            if (classified == ConnectFailureClass.Unknown) ConnectFailureClass.ConnectTimeout else classified
        }
    }

    private fun classifyEngineFailure(error: Throwable?): ConnectFailureClass {
        val classified = ConnectFailureClassifier.classifyMessage(error?.message)
        return when (classified) {
            ConnectFailureClass.TlsHandshake,
            ConnectFailureClass.ConnectRefused,
            ConnectFailureClass.ConnectTimeout,
            ConnectFailureClass.NetworkUnreachable,
            -> classified
            else -> ConnectFailureClass.EngineCrash
        }
    }

    private fun notification(): Notification = notificationFactory.build(
        channelId = NotificationChannelId,
        blackholeActive = blackholeActive,
        snapshot = stateMachine.snapshot,
        stats = synchronized(notificationStatsLock) { latestNotificationStats },
    )

    private fun refreshForegroundNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NotificationId, notification())
        }
    }

    private data class QualityReferenceMeasurement(
        val networkKey: String,
        val result: InternetBaselineProber.DetailedResult?,
        val measuredAtMs: Long,
    )

    companion object {
        /** Total deadline for the bootstrap resolver race; each candidate gets
         * at most a fraction of it, so slow-but-alive networks still resolve
         * while dead candidates stop costing connect latency quickly. */
        private const val BootstrapDnsProbeTimeoutMs = 1_500L
        /** Mirrors the provider-baseline cache TTL used by the measurement UI. */
        private const val BaselineReferenceMaxAgeMs = 3L * 60 * 60 * 1000
        /** Process-wide hook let latency probes exclude their sockets from the
         *  tunnel without binding to the service. Non-null only while the
         *  service instance is alive; protecting a socket is harmless when no
         *  tunnel interface exists. */
        @Volatile
        var socketProtector: ((Socket) -> Boolean)? = null

        const val ActionStart = "ing.plexus.vpn.action.START"
        const val ActionStop = "ing.plexus.vpn.action.STOP"
        const val ExtraMarkDesiredOff = "ing.plexus.vpn.extra.MARK_DESIRED_OFF"
        const val ExtraEphemeralTunnel = "ing.plexus.vpn.extra.EPHEMERAL_TUNNEL"
        private const val NotificationId = 42
        private const val NotificationChannelId = "vpn-status"
        private const val NotificationInteractiveUpdateMs = 1_000L
        private const val NotificationBackgroundUpdateMs = 15_000L
        private const val ProofLogTag = "PlexusVpnProof"
        private const val SplitTunnelRestartDebounceMs = 750L
        private const val PostConnectFlushDelayMs = 8_000L
        private const val MonitorAvailabilityFlushIntervalMs = 20 * 60 * 1000L
        private const val MonitorIntervalMs = 15_000L
        private const val NetworkShapeEvaluationDebounceMs = 3_000L
        /** Safety re-poll while a connect is parked offline; the connectivity
         *  callback is the real wakeup, this only covers registration failure. */
        private const val OfflineWaitPollMs = 60_000L
        private const val ConnectProgressStallTimeoutMs = 35_000L
        private const val ConnectStallWatchdogGraceMs = 5_000L
        private const val ProbeHardBudgetGraceMs = 1_000L
        private const val MonitorSteadyIntervalMs = 60_000L
        private const val NightMonitorIntervalMs = 120_000L
        private const val NightMonitorSteadyIntervalMs = 300_000L
        private const val MonitorSteadyAfterSuccesses = 4
        private const val MonitorProbeTimeoutMs = 5_000L
        /** Passive traffic suppresses liveness probes but not quality evidence.
         *  The quality cadence is deliberately low: every sample is tunnel-metered,
         *  while two samples inside the policy evidence window still bound a
         *  shaped-route failover to minutes rather than the former never. */
        private const val QualityProbeIntervalMs = 5 * 60 * 1000L
        private const val NightQualityProbeIntervalMs = 15 * 60 * 1000L
        /** Per-reference-group budget for the rare direct physical-network
         *  latency veto probe. The existing classifier gives global and RU
         *  groups independent budgets, so the worst case is twice this value. */
        private const val QualityReferenceProbeTimeoutMs = 3_000L
        /** Suspect samples during one episode reuse the direct reference instead
         *  of turning every accelerated confirmation probe into a new physical
         *  network visibility round. The value intentionally matches the
         *  availability baseline cache horizon. */
        private const val QualityReferenceCacheMs = 2 * 60 * 1000L
        /** Endpoint+network baselines are process-local hints, not a durable
         *  network history. Keep the map bounded across roaming attachments. */
        private const val QualityBaselineMaxEntries = 32
        /** Verbose success evidence is throttled hard: it exists to answer
         *  "was the tunnel verified alive around time T", not to mirror the
         *  probe cadence into the ring. */
        private const val VerifySuccessLogIntervalMs = 15 * 60 * 1000L
        private const val PassiveTrafficThresholdBytes = 32_768L
        private const val TunnelIpv4Address = "10.0.0.2"
        private const val XrayInterfaceMtu = 1500
        private const val ReserveMinimumDwellMs = 120_000L
        private const val RecoveryProbeIntervalMs = 60_000L
        private const val NightRecoveryProbeIntervalMs = 600_000L
        private const val RecoveryProbeTimeoutMs = 6_000L
        private const val DirectRuProbeIntervalMs = 120_000L
        private const val NightDirectRuProbeIntervalMs = 600_000L
        private const val DirectRuProbeTimeoutMs = 9_000L
        private const val InternetBaselineProbeTimeoutMs = 6_000L
        private const val RecoveryProbeEndpointLimit = 3
        private const val RequiredRecoverySuccesses = 3
        private const val FailedRecoveryHolddownMs = 300_000L
    }
}
