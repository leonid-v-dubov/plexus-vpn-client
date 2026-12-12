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
        countryPresetEnabled = preferences.getBoolean(KeyCountryPresetEnabled, false),
        domainBypassEnabled = preferences.getBoolean(KeyDomainBypassEnabled, true),
        killSwitchEnabled = preferences.getBoolean(KeyKillSwitchEnabled, false),
        nightSaverEnabled = preferences.getBoolean(KeyNightSaverEnabled, false),
        nightSaverStartMinute = preferences.getInt(KeyNightSaverStartMinute, 0),
        nightSaverEndMinute = preferences.getInt(KeyNightSaverEndMinute, 6 * 60),
        nightSaverTrafficLimitEnabled = preferences.getBoolean(KeyNightSaverTrafficLimitEnabled, true),
        nightSaverAllowedApps = nightSaverAllowedApps(),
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

    /** The country preset is a persistent checkbox: enabling unions the preset
     * packages into the exclusions and turns split tunneling on; disabling
     * subtracts them again. A package the user picked by hand overlaps only if
     * it is literally part of the preset, so the subtractive edge is narrow. */
    fun setCountryPresetEnabled(enabled: Boolean, packageNames: Set<String>) {
        val updated = preferences.getStringSet(KeySplitTunnelExclusions, emptySet()).orEmpty().toMutableSet()
        if (enabled) updated.addAll(packageNames) else updated.removeAll(packageNames)
        updated.remove(ownPackageName)
        preferences.edit()
            .putBoolean(KeyCountryPresetEnabled, enabled)
            .putBoolean(KeySplitTunnelEnabled, enabled || preferences.getBoolean(KeySplitTunnelEnabled, false))
            .putStringSet(KeySplitTunnelExclusions, updated)
            .apply()
    }

    fun countryPresetEnabled(): Boolean = preferences.getBoolean(KeyCountryPresetEnabled, false)

    /** True once the user has flipped the preset checkbox in either direction.
     *  An absent key means they never made a choice and the default-on
     *  materialization may still apply on a cataloged network. */
    fun hasCountryPresetChoice(): Boolean = preferences.contains(KeyCountryPresetEnabled)

    /** Writes only the preset flag without touching the exclusion set:
     *  unchecking one catalog app in the picker breaks the preset promise,
     *  but the remaining catalog apps must stay excluded. */
    fun setCountryPresetFlagOnly(enabled: Boolean) {
        preferences.edit().putBoolean(KeyCountryPresetEnabled, enabled).apply()
    }

    /** The automatic per-country domain bypass defaults ON: it is the shipping
     *  behavior since the first preset release, and flipping the default off
     *  would silently break anti-blocking for the existing user base. */
    fun setDomainBypassEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyDomainBypassEnabled, enabled).apply()
    }

    fun domainBypassEnabled(): Boolean = preferences.getBoolean(KeyDomainBypassEnabled, true)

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
        unregisterPreferenceChangeListener(listener)
    }

    fun unregisterPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun registerNightSaverChangeListener(onChanged: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in NightSaverPreferenceKeys) onChanged()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun setNightSaverEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyNightSaverEnabled, enabled).apply()
    }

    fun nightSaverEnabled(): Boolean = preferences.getBoolean(KeyNightSaverEnabled, false)

    fun setNightSaverWindow(startMinute: Int, endMinute: Int) {
        preferences.edit()
            .putInt(KeyNightSaverStartMinute, startMinute.coerceIn(0, 24 * 60 - 1))
            .putInt(KeyNightSaverEndMinute, endMinute.coerceIn(0, 24 * 60 - 1))
            .apply()
    }

    fun nightSaverStartMinute(): Int = preferences.getInt(KeyNightSaverStartMinute, 0)

    fun nightSaverEndMinute(): Int = preferences.getInt(KeyNightSaverEndMinute, 6 * 60)

    fun setNightSaverTrafficLimitEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyNightSaverTrafficLimitEnabled, enabled).apply()
    }

    fun nightSaverTrafficLimitEnabled(): Boolean = preferences.getBoolean(KeyNightSaverTrafficLimitEnabled, true)

    /** Null means the factory default messenger catalog. Once the user toggles
     * one row the whole effective list is materialized, so later catalog edits
     * never silently override a deliberate choice. */
    fun nightSaverAllowedApps(): Set<String> =
        preferences.getStringSet(KeyNightSaverAllowedApps, null)?.toSet()
            ?: NightSaverPackagePolicy.DefaultMessengerPackages

    fun setNightSaverAllowedApp(packageName: String, allowed: Boolean) {
        val updated = nightSaverAllowedApps().toMutableSet()
        if (allowed) updated.add(packageName) else updated.remove(packageName)
        preferences.edit().putStringSet(KeyNightSaverAllowedApps, updated).apply()
    }

    fun setKillSwitchEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyKillSwitchEnabled, enabled).apply()
    }

    fun killSwitchEnabled(): Boolean = preferences.getBoolean(KeyKillSwitchEnabled, false)

    /** User intent for tunnel availability. Unlike transient UI state this is
     * written synchronously: a system kill can arrive immediately after the
     * toggle, and recovery must not guess the user's intent from a stale cache. */
    fun setVpnDesiredConnected(connected: Boolean) {
        preferences.edit()
            .putBoolean(KeyVpnDesiredConnected, connected)
            .putLong(KeyVpnDesiredConnectedAt, System.currentTimeMillis())
            .commit()
    }

    fun vpnDesiredConnected(): Boolean = preferences.getBoolean(KeyVpnDesiredConnected, false)

    fun vpnDesiredConnectedAt(): Long = preferences.getLong(KeyVpnDesiredConnectedAt, 0L)

    /** Whether this desired-state session has ever reached a verified tunnel.
     * Connect retries are reserved for restoring an interrupted working session;
     * a first attempt that never connected must not silently retry forever behind
     * an error screen that looks "off" to the user. */
    fun setVpnSessionWasConnected(connected: Boolean) {
        preferences.edit().putBoolean(KeyVpnSessionWasConnected, connected).commit()
    }

    fun vpnSessionWasConnected(): Boolean = preferences.getBoolean(KeyVpnSessionWasConnected, false)

    fun setVpnPauseUntil(epochMs: Long?) {
        val editor = preferences.edit()
        if (epochMs == null) editor.remove(KeyVpnPauseUntil) else editor.putLong(KeyVpnPauseUntil, epochMs)
        editor.commit()
    }

    fun vpnPauseUntil(): Long = preferences.getLong(KeyVpnPauseUntil, 0L)

    fun automaticSubscriptionRefreshAttemptAt(): Long = preferences.getLong(KeyAutomaticSubscriptionRefreshAttemptAt, 0L)

    fun setAutomaticSubscriptionRefreshAttemptAt(epochMs: Long) {
        preferences.edit().putLong(KeyAutomaticSubscriptionRefreshAttemptAt, epochMs).apply()
    }

    fun providerBaselineMbps(networkKey: String, nowEpochMs: Long, maxAgeMs: Long): Double? {
        val measuredAt = preferences.getLong(providerBaselineAtKey(networkKey), 0L)
        if (measuredAt <= 0L || nowEpochMs - measuredAt > maxAgeMs) return null
        val value = preferences.getFloat(providerBaselineMbpsKey(networkKey), 0f).toDouble()
        return value.takeIf { it.isFinite() && it > 0.0 }
    }

    fun setProviderBaselineMbps(networkKey: String, mbps: Double, nowEpochMs: Long) {
        if (!mbps.isFinite() || mbps <= 0.0) return
        preferences.edit()
            .putFloat(providerBaselineMbpsKey(networkKey), mbps.toFloat())
            .putLong(providerBaselineAtKey(networkKey), nowEpochMs)
            .apply()
    }

    companion object {
        private const val PreferencesName = "vpn_settings"
        private const val KeyThemeMode = "theme_mode"
        private const val KeyLanguage = "language"
        private const val KeySplitTunnelEnabled = "split_tunnel_enabled"
        private const val KeySplitTunnelExclusions = "split_tunnel_exclusions"
        private const val KeyDomainBypassEnabled = "domain_bypass_enabled"
        private const val KeyCountryPresetEnabled = "country_preset_enabled"
        private const val KeyKillSwitchEnabled = "kill_switch_enabled"
        private const val KeyVpnDesiredConnected = "vpn_desired_connected"
        private const val KeyVpnDesiredConnectedAt = "vpn_desired_connected_at"
        private const val KeyVpnSessionWasConnected = "vpn_session_was_connected"
        private const val KeyVpnPauseUntil = "vpn_pause_until"
        private const val KeyAutomaticSubscriptionRefreshAttemptAt = "automatic_subscription_refresh_attempt_at"
        private const val KeyNightSaverEnabled = "night_saver_enabled"
        private const val KeyNightSaverStartMinute = "night_saver_start_minute"
        private const val KeyNightSaverEndMinute = "night_saver_end_minute"
        private const val KeyNightSaverTrafficLimitEnabled = "night_saver_traffic_limit_enabled"
        private const val KeyNightSaverAllowedApps = "night_saver_allowed_apps"
        private val NightSaverPreferenceKeys = setOf(
            KeyNightSaverEnabled,
            KeyNightSaverStartMinute,
            KeyNightSaverEndMinute,
            KeyNightSaverTrafficLimitEnabled,
            KeyNightSaverAllowedApps,
        )
        private const val ProviderBaselineMbpsPrefix = "provider_baseline_mbps_v4_"
        private const val ProviderBaselineAtPrefix = "provider_baseline_at_v4_"

        private fun providerBaselineMbpsKey(networkKey: String) = ProviderBaselineMbpsPrefix + networkKey
        private fun providerBaselineAtKey(networkKey: String) = ProviderBaselineAtPrefix + networkKey

        fun languageTag(context: Context): String? = when (VpnSettingsStore(context).load().language) {
            PlexusLanguage.System -> null
            PlexusLanguage.English -> "en"
            PlexusLanguage.German -> "de"
            PlexusLanguage.Russian -> "ru"
        }
    }
}
