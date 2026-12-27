package ing.plexus.vpn.ui

import androidx.compose.ui.graphics.ImageBitmap
import ing.plexus.vpn.core.domain.SplitTunnelMode

enum class SettingsPage {
    Home,
    SplitTunneling,
    DnsFiltering,
    KillSwitch,
    NightSaver,
    Reliability,
    Subscription,
    Diagnostics,
    Feedback,
}

enum class FeedbackSendError {
    Network,
    RateLimited,
    SignInRequired,
}

data class FeedbackScreenshotUiState(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val preview: ImageBitmap? = null,
)

data class FeedbackUiState(
    val text: String = "",
    val attachDiagnostics: Boolean = false,
    val screenshots: List<FeedbackScreenshotUiState> = emptyList(),
    val authenticated: Boolean = true,
    val sending: Boolean = false,
    val sent: Boolean = false,
    val error: FeedbackSendError? = null,
)

data class SubscriptionQuotaUiState(
    val label: String,
    val value: String,
    val percentText: String? = null,
    val progress: Float? = null,
    val note: String? = null,
)

data class SubscriptionMetaItem(
    val label: String,
    val value: String,
)

data class SubscriptionSettingsUiState(
    val installed: Boolean = false,
    val title: String? = null,
    val summary: String = "",
    val quota: SubscriptionQuotaUiState? = null,
    val metaItems: List<SubscriptionMetaItem> = emptyList(),
    val autoRefreshNote: String? = null,
    val importing: Boolean = false,
    val provisioning: Boolean = false,
    val errorMessage: String? = null,
    val editorVisible: Boolean = false,
)

enum class PlexusThemeMode {
    System,
    Light,
    Dark,
}

enum class PlexusLanguage {
    System,
    English,
    German,
    Russian,
}

data class SplitTunnelAppChoice(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
)

data class VpnSettingsUiState(
    val themeMode: PlexusThemeMode = PlexusThemeMode.System,
    val language: PlexusLanguage = PlexusLanguage.System,
    val splitTunnelEnabled: Boolean = false,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.Exclude,
    val splitTunnelAppsEnabled: Boolean = false,
    val splitTunnelAppsMode: SplitTunnelMode = SplitTunnelMode.Exclude,
    val splitTunnelDomainsEnabled: Boolean = false,
    val splitTunnelDomainsMode: SplitTunnelMode = SplitTunnelMode.Exclude,
    val splitTunnelApplyPending: Boolean = false,
    val splitTunnelExclusions: Set<String> = emptySet(),
    val splitTunnelInclusions: Set<String> = emptySet(),
    val splitTunnelExcludeDomainAtoms: List<String>? = null,
    val splitTunnelIncludeDomainAtoms: List<String>? = null,
    val splitTunnelSyncEnabled: Boolean = false,
    val splitTunnelSyncBusy: Boolean = false,
    val splitTunnelSyncError: Boolean = false,
    val countryPresetEnabled: Boolean = false,
    val domainBypassEnabled: Boolean = true,
    val dnsFilteringAvailable: Boolean = false,
    val dnsFilterEnabled: Boolean = true,
    val dnsFilterAdsTrackersEnabled: Boolean = true,
    val dnsFilterThreatsEnabled: Boolean = true,
    val dnsFilterAllowlist: List<String> = emptyList(),
    val splitTunnelApps: List<SplitTunnelAppChoice> = emptyList(),
    val killSwitchEnabled: Boolean = false,
    val nightSaverEnabled: Boolean = false,
    val nightSaverStartMinute: Int = 0,
    val nightSaverEndMinute: Int = 6 * 60,
    val nightSaverTrafficLimitEnabled: Boolean = true,
    val nightSaverAllowedApps: Set<String> = emptySet(),
    val diagnosticsVerboseEnabled: Boolean = false,
    val availabilityReportingEnabled: Boolean = false,
    val showConnectionRoute: Boolean = false,
    val experimentalRevealed: Boolean = false,
    val batteryOptimizationExempt: Boolean? = null,
    val tunnelActive: Boolean = false,
    val hardLockdownEnabled: Boolean? = null,
    val alwaysOnEnabled: Boolean? = null,
)

fun orderSplitTunnelApps(
    apps: List<SplitTunnelAppChoice>,
    exclusions: Set<String>,
): List<SplitTunnelAppChoice> {
    val (excluded, allowed) = apps.partition { it.packageName in exclusions }
    return excluded + allowed
}
