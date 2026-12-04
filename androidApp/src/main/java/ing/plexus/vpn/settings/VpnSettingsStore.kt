package ing.plexus.vpn.settings

import android.content.Context
import android.content.SharedPreferences
import ing.plexus.vpn.ui.PlexusLanguage
import ing.plexus.vpn.ui.PlexusThemeMode
import ing.plexus.vpn.ui.VpnSettingsUiState

class VpnSettingsStore(context: Context) {
    private val ownPackageName = context.packageName
    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    fun load(): VpnSettingsUiState = VpnSettingsUiState(
        themeMode = preferences.getString(KeyThemeMode, null)
            ?.let { runCatching { PlexusThemeMode.valueOf(it) }.getOrNull() }
            ?: PlexusThemeMode.System,
        language = preferences.getString(KeyLanguage, null)
            ?.let { runCatching { PlexusLanguage.valueOf(it) }.getOrNull() }
            ?: PlexusLanguage.System,
        splitTunnelEnabled = preferences.getBoolean(KeySplitTunnelEnabled, false),
        splitTunnelExclusions = effectiveSplitTunnelExclusions(),
        killSwitchEnabled = preferences.getBoolean(KeyKillSwitchEnabled, false),
    )

    fun setThemeMode(mode: PlexusThemeMode) {
        preferences.edit().putString(KeyThemeMode, mode.name).apply()
    }

    fun setLanguage(language: PlexusLanguage) {
        preferences.edit().putString(KeyLanguage, language.name).apply()
    }

    fun setSplitTunnelEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeySplitTunnelEnabled, enabled).apply()
    }

    fun setSplitTunnelExcluded(packageName: String, excluded: Boolean) {
        val updated = preferences.getStringSet(KeySplitTunnelExclusions, emptySet()).orEmpty().toMutableSet()
        if (excluded) updated.add(packageName) else updated.remove(packageName)
        preferences.edit().putStringSet(KeySplitTunnelExclusions, updated).apply()
    }

    fun splitTunnelExclusions(): Set<String> = effectiveSplitTunnelExclusions()

    private fun effectiveSplitTunnelExclusions(): Set<String> =
        preferences.getStringSet(KeySplitTunnelExclusions, emptySet()).orEmpty().toSet() - ownPackageName

    fun splitTunnelEnabled(): Boolean = preferences.getBoolean(KeySplitTunnelEnabled, false)

    fun registerSplitTunnelChangeListener(onChanged: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KeySplitTunnelEnabled || key == KeySplitTunnelExclusions) onChanged()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun unregisterSplitTunnelChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun setKillSwitchEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyKillSwitchEnabled, enabled).apply()
    }

    fun killSwitchEnabled(): Boolean = preferences.getBoolean(KeyKillSwitchEnabled, false)

    companion object {
        private const val PreferencesName = "vpn_settings"
        private const val KeyThemeMode = "theme_mode"
        private const val KeyLanguage = "language"
        private const val KeySplitTunnelEnabled = "split_tunnel_enabled"
        private const val KeySplitTunnelExclusions = "split_tunnel_exclusions"
        private const val KeyKillSwitchEnabled = "kill_switch_enabled"

        fun languageTag(context: Context): String? = when (VpnSettingsStore(context).load().language) {
            PlexusLanguage.System -> null
            PlexusLanguage.English -> "en"
            PlexusLanguage.German -> "de"
            PlexusLanguage.Russian -> "ru"
        }
    }
}
