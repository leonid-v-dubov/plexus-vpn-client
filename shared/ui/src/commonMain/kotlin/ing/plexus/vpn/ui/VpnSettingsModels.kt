package ing.plexus.vpn.ui

import androidx.compose.ui.graphics.ImageBitmap

enum class SettingsPage {
    Home,
    SplitTunneling,
    KillSwitch,
}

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
    val splitTunnelExclusions: Set<String> = emptySet(),
    val splitTunnelApps: List<SplitTunnelAppChoice> = emptyList(),
    val killSwitchEnabled: Boolean = false,
    val tunnelActive: Boolean = false,
    val hardLockdownEnabled: Boolean? = null,
)
