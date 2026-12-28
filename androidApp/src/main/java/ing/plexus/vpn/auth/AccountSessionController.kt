package ing.plexus.vpn.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.core.subscription.LegacySubscriptionRepository
import ing.plexus.vpn.core.subscription.SubscriptionOperationResult
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the account session machine: password/google sign-in, registration
 *  with ALTCHA proofs, bearer migration, profile provisioning with its
 *  permission-projection retry loop, session-expiry handling and sign-out.
 *  The activity keeps the screens and the tunnel control; everything about
 *  *who is signed in and whether their profile is provisioned* lives here so
 *  the retry/expiry logic is testable without a UI. */
class AccountSessionController(
    private val scope: CoroutineScope,
    private val authClient: VpnAuthClient,
    private val repository: LegacySubscriptionRepository,
    private val subscriptionProvider: () -> SubscriptionSnapshot?,
    private val onSubscriptionChanged: (SubscriptionSnapshot?) -> Unit,
    private val isTunnelActive: () -> Boolean,
    private val connectTunnel: () -> Unit,
    private val stopTunnelForSignOut: () -> Unit,
    private val provisionVkturnDevicePeer: (SubscriptionSnapshot?) -> Unit,
    private val closeSettingsForReconnect: () -> Unit,
    private val closeSettings: () -> Unit,
    private val markUserDisconnected: () -> Unit,
    private val clearFeedbackSignInError: () -> Unit,
    private val clearSubscriptionError: () -> Unit,
    private val clearPostProvisionUiState: () -> Unit,
) {

    var authSignedIn by mutableStateOf(false)
        private set
    var authBusy by mutableStateOf(false)
        private set
    var authFailed by mutableStateOf(false)
        private set
    var authSessionExpired by mutableStateOf(false)
        private set
    var signInRequested by mutableStateOf(false)
        private set
    var registrationRequested by mutableStateOf(false)
        private set
    var registrationBusy by mutableStateOf(false)
        private set
    var registrationFailed by mutableStateOf(false)
        private set
    var registrationPolicyError by mutableStateOf(false)
        private set
    var registrationSuccess by mutableStateOf(false)
        private set
    var provisioningSubscription by mutableStateOf(false)
        private set
    var provisionSettingsError by mutableStateOf(false)
        private set
    var provisionFailed by mutableStateOf(false)
        private set
    var authGoogleClientId by mutableStateOf<String?>(null)
        private set

    private var signInProvisionsProfile = true
    private var bearerMigrationInProgress = false

    fun seedSignedIn() {
        authSignedIn = authClient.signedIn
    }

    fun refreshSignedInFlag() {
        authSignedIn = authClient.signedIn
    }

    fun markGoogleFailure() {
        authFailed = true
    }

    fun openRegistration() {
        authFailed = false
        registrationRequested = true
    }

    fun closeSignIn() {
        signInRequested = false
        authFailed = false
        authSessionExpired = false
    }

    fun loadAuthProviders() {
        scope.launch {
            val clientId = withContext(Dispatchers.IO) { authClient.googleClientId() }
            authGoogleClientId = clientId
        }
    }

    fun passwordSignIn(email: String, password: String) {
        authenticate { authClient.login(email, password) }
    }

    fun googleSignIn(idToken: String) {
        authenticate { authClient.google(idToken) }
    }

    /** Registration submit: mint a fresh single-use ALTCHA proof for every attempt —
     * a rejected payload can never be replayed — then create the account. The solve
     * is a few hundred milliseconds of SHA-256 brute force on IO, invisible inside
     * the network round trip. */
    fun performRegistration(name: String, handle: String, email: String, password: String) {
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

    fun closeRegistration() {
        registrationRequested = false
        registrationFailed = false
        registrationPolicyError = false
        registrationSuccess = false
    }

    fun requestSignInForFeedback() {
        signInProvisionsProfile = false
        authFailed = false
        authSessionExpired = false
        signInRequested = true
        loadAuthProviders()
    }

    fun ensureAuthBearer() {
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
                if (signInProvisionsProfile || subscriptionProvider() == null) {
                    bootstrapProvisionedSubscription()
                } else {
                    authBusy = false
                    authFailed = false
                }
                signInProvisionsProfile = true
                clearFeedbackSignInError()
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

    fun bootstrapProvisionedSubscription() {
        authBusy = true
        scope.launch {
            val run = withContext(Dispatchers.IO) { provisionWithRetries() }
            authBusy = false
            val result = run.result
            when {
                run.sessionExpired -> handleExpiredAuthSession()
                result?.success == true -> {
                    onSubscriptionChanged(result.snapshot)
                    provisionVkturnDevicePeer(result.snapshot)
                    authFailed = false
                    authSessionExpired = false
                    provisionFailed = false
                    clearSubscriptionError()
                }
                else -> provisionFailed = true
            }
        }
    }

    /** Settings-triggered provisioning: the signed-in account's server-side
     *  VPN profile replaces (or installs) the local subscription. A signed-out
     *  user is routed through the sign-in screen first — a successful sign-in
     *  bootstraps the same profile. */
    fun provisionSubscriptionFromSettings() {
        if (!authSignedIn) {
            signInProvisionsProfile = true
            signInRequested = true
            return
        }
        if (provisioningSubscription) return
        provisioningSubscription = true
        provisionSettingsError = false
        clearSubscriptionError()
        scope.launch {
            val run = withContext(Dispatchers.IO) { provisionWithRetries() }
            provisioningSubscription = false
            val result = run.result
            when {
                run.sessionExpired -> handleExpiredAuthSession()
                result?.success == true -> {
                    val reconnectTunnel = isTunnelActive()
                    onSubscriptionChanged(result.snapshot)
                    provisionVkturnDevicePeer(result.snapshot)
                    provisionSettingsError = false
                    clearPostProvisionUiState()
                    if (reconnectTunnel) {
                        closeSettingsForReconnect()
                        connectTunnel()
                    }
                }
                else -> provisionSettingsError = true
            }
        }
    }

    fun retryProvisioning() {
        if (!authSignedIn || subscriptionProvider() != null) return
        provisionFailed = false
        bootstrapProvisionedSubscription()
    }

    fun signOutAndWipeLocalProfile() {
        markUserDisconnected()
        if (isTunnelActive()) {
            stopTunnelForSignOut()
        }
        scope.launch {
            withContext(Dispatchers.IO) { authClient.logout() }
            repository.removeSubscription()
            onSubscriptionChanged(null)
            authSignedIn = false
            authFailed = false
            authSessionExpired = false
            provisionFailed = false
            closeSettings()
            loadAuthProviders()
        }
    }
}
