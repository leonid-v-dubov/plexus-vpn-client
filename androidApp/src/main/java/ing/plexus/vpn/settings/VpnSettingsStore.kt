package ing.plexus.vpn.settings

import android.content.Context
import android.content.SharedPreferences
import ing.plexus.vpn.core.domain.DnsFilterConfig
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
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
        splitTunnelMode = splitTunnelMode(),
        splitTunnelAppsEnabled = splitTunnelAppsEnabled(),
        splitTunnelAppsMode = splitTunnelAppsMode(),
        splitTunnelDomainsEnabled = splitTunnelDomainsEnabled(),
        splitTunnelDomainsMode = splitTunnelDomainsMode(),
        splitTunnelExclusions = effectiveSplitTunnelExclusions(),
        splitTunnelInclusions = splitTunnelInclusions(),
        splitTunnelExcludeDomainAtoms = splitTunnelExcludeDomainAtoms(),
        splitTunnelIncludeDomainAtoms = splitTunnelIncludeDomainAtoms(),
        splitTunnelSyncEnabled = splitTunnelSyncEnabled(),
        countryPresetEnabled = preferences.getBoolean(KeyCountryPresetEnabled, false),
        domainBypassEnabled = preferences.getBoolean(KeyDomainBypassEnabled, true),
        dnsFilterEnabled = dnsFilterEnabled(),
        dnsFilterAdsTrackersEnabled = dnsFilterAdsTrackersEnabled(),
        dnsFilterThreatsEnabled = dnsFilterThreatsEnabled(),
        dnsFilterAllowlist = dnsFilterAllowlist(),
        killSwitchEnabled = preferences.getBoolean(KeyKillSwitchEnabled, false),
        nightSaverEnabled = preferences.getBoolean(KeyNightSaverEnabled, false),
        nightSaverStartMinute = preferences.getInt(KeyNightSaverStartMinute, 0),
        nightSaverEndMinute = preferences.getInt(KeyNightSaverEndMinute, 6 * 60),
        nightSaverTrafficLimitEnabled = preferences.getBoolean(KeyNightSaverTrafficLimitEnabled, true),
        nightSaverAllowedApps = nightSaverAllowedApps(),
        availabilityReportingEnabled = availabilityReportingEnabled(),
        showConnectionRoute = showConnectionRoute(),
        experimentalRevealed = experimentalRevealed(),
    )

    /** Device-local manual endpoint switch statistics backing the quick-switch
     * row on the main screen. Counts never sync across devices: they describe
     * habits on this device only. Manual concrete selections are counted, the
     * automatic mode id is not. */
    fun recordEndpointUse(endpointId: String) {
        val counts = endpointUsageCounts().toMutableMap()
        counts[endpointId] = (counts[endpointId] ?: 0) + 1
        val serialized = counts.entries
            .sortedByDescending { it.value }
            .take(12)
            .joinToString(";") { "${it.key}:${it.value}" }
        preferences.edit().putString(KeyEndpointUseCounts, serialized).apply()
    }

    fun endpointUsageCounts(): Map<String, Int> =
        preferences.getString(KeyEndpointUseCounts, null)
            ?.split(";")
            ?.mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size == 2) {
                    parts[0] to (parts[1].toIntOrNull() ?: return@mapNotNull null)
                } else {
                    null
                }
            }
            ?.toMap()
            .orEmpty()

    fun setThemeMode(mode: PlexusThemeMode) {
        preferences.edit().putString(KeyThemeMode, mode.name).apply()
    }

    fun setLanguage(language: PlexusLanguage) {
        preferences.edit().putString(KeyLanguage, language.name).apply()
    }

    fun setSplitTunnelEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeySplitTunnelEnabled, enabled).apply()
    }

    /** Per-entity apps contour enable. Installs migrating from the unified
     * model fall back to the legacy master switch, so an active setup keeps
     * both contours enabled and an inactive one keeps them off. */
    fun splitTunnelAppsEnabled(): Boolean =
        if (preferences.contains(KeySplitTunnelAppsEnabled)) {
            preferences.getBoolean(KeySplitTunnelAppsEnabled, false)
        } else {
            splitTunnelEnabled()
        }

    fun setSplitTunnelAppsEnabled(enabled: Boolean) {
        // enable flags are device-local and never part of the synced content,
        // so flipping a contour must not dirty the sync mirror
        preferences.edit().putBoolean(KeySplitTunnelAppsEnabled, enabled).apply()
    }

    /** Per-entity domains contour enable. The migration fallback is on
     * whenever anything domain-side was already live — the master switch, the
     * default-on country catalog or a hand-edited atom list — because the
     * catalog bypass is load-bearing anti-blocking behavior that a migration
     * must never silently switch off. */
    fun splitTunnelDomainsEnabled(): Boolean =
        if (preferences.contains(KeySplitTunnelDomainsEnabled)) {
            preferences.getBoolean(KeySplitTunnelDomainsEnabled, false)
        } else {
            splitTunnelEnabled() || domainBypassEnabled() ||
                preferences.contains(KeySplitTunnelExcludeDomains) ||
                preferences.contains(KeySplitTunnelIncludeDomains)
        }

    fun setSplitTunnelDomainsEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeySplitTunnelDomainsEnabled, enabled).apply()
    }

    fun splitTunnelAppsMode(): SplitTunnelMode =
        preferences.getString(KeySplitTunnelAppsMode, null)
            ?.let { runCatching { SplitTunnelMode.valueOf(it) }.getOrNull() }
            ?: splitTunnelMode()

    fun setSplitTunnelAppsMode(mode: SplitTunnelMode) {
        preferences.edit().putString(KeySplitTunnelAppsMode, mode.name).apply()
        markSplitTunnelLocalEdited()
    }

    fun splitTunnelDomainsMode(): SplitTunnelMode =
        preferences.getString(KeySplitTunnelDomainsMode, null)
            ?.let { runCatching { SplitTunnelMode.valueOf(it) }.getOrNull() }
            ?: splitTunnelMode()

    fun setSplitTunnelDomainsMode(mode: SplitTunnelMode) {
        preferences.edit().putString(KeySplitTunnelDomainsMode, mode.name).apply()
        markSplitTunnelLocalEdited()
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
        markSplitTunnelLocalEdited()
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
        markSplitTunnelLocalEdited()
    }

    fun splitTunnelExclusions(): Set<String> = effectiveSplitTunnelExclusions()

    private fun effectiveSplitTunnelExclusions(): Set<String> =
        preferences.getStringSet(KeySplitTunnelExclusions, emptySet()).orEmpty().toSet() - ownPackageName

    fun splitTunnelInclusions(): Set<String> =
        preferences.getStringSet(KeySplitTunnelInclusions, emptySet()).orEmpty().toSet() - ownPackageName

    fun setSplitTunnelIncluded(packageName: String, included: Boolean) {
        val updated = preferences.getStringSet(KeySplitTunnelInclusions, emptySet()).orEmpty().toMutableSet()
        if (included) updated.add(packageName) else updated.remove(packageName)
        updated.remove(ownPackageName)
        preferences.edit().putStringSet(KeySplitTunnelInclusions, updated).apply()
        markSplitTunnelLocalEdited()
    }

    fun splitTunnelMode(): SplitTunnelMode = preferences.getString(KeySplitTunnelMode, null)
        ?.let { runCatching { SplitTunnelMode.valueOf(it) }.getOrNull() }
        ?: SplitTunnelMode.Exclude

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        preferences.edit().putString(KeySplitTunnelMode, mode.name).apply()
        markSplitTunnelLocalEdited()
    }

    /** Null means the account/local list was never set; for exclusion that
     * preserves catalog behavior, while a present empty list is a deliberate
     * clearing. The newline storage format is local-only and never logged. */
    fun splitTunnelExcludeDomainAtoms(): List<String>? = domainAtoms(KeySplitTunnelExcludeDomains)

    fun splitTunnelIncludeDomainAtoms(): List<String>? = domainAtoms(KeySplitTunnelIncludeDomains)

    fun setSplitTunnelExcludeDomainAtoms(atoms: List<String>?) {
        putDomainAtoms(KeySplitTunnelExcludeDomains, atoms)
        markSplitTunnelLocalEdited()
    }

    fun setSplitTunnelIncludeDomainAtoms(atoms: List<String>?) {
        putDomainAtoms(KeySplitTunnelIncludeDomains, atoms)
        markSplitTunnelLocalEdited()
    }

    private fun domainAtoms(key: String): List<String>? {
        if (!preferences.contains(key)) return null
        return preferences.getString(key, null)
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
    }

    private fun putDomainAtoms(key: String, atoms: List<String>?) {
        val editor = preferences.edit()
        if (atoms == null) editor.remove(key) else editor.putString(key, atoms.joinToString("\n"))
        editor.apply()
    }

    fun splitTunnelSyncEnabled(): Boolean = preferences.getBoolean(KeySplitTunnelSyncEnabled, false)

    fun setSplitTunnelSyncEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeySplitTunnelSyncEnabled, enabled).apply()
    }

    fun splitTunnelLocalUpdatedAt(): Long = preferences.getLong(KeySplitTunnelLocalUpdatedAt, 0L)

    fun splitTunnelSyncedUpdatedAt(): Long = preferences.getLong(KeySplitTunnelSyncedUpdatedAt, 0L)

    /** Applying an account state is not a local edit: both timestamps move to
     * the account revision so the next sync pass does not immediately upload
     * the just-downloaded value back. */
    fun applySyncedSplitTunnelState(state: SplitTunnelV3, syncEnabled: Boolean = true) {
        val editor = preferences.edit()
            .putString(KeySplitTunnelMode, state.mode.name)
            .putString(KeySplitTunnelAppsMode, state.effectiveAppMode.name)
            .putString(KeySplitTunnelDomainsMode, state.effectiveDomainMode.name)
            .putStringSet(KeySplitTunnelExclusions, state.excludeApps.toSet() - ownPackageName)
            .putStringSet(KeySplitTunnelInclusions, state.includeApps.toSet() - ownPackageName)
            .putBoolean(KeySplitTunnelSyncEnabled, syncEnabled)
            .putLong(KeySplitTunnelLocalUpdatedAt, state.updatedAtEpochMs)
            .putLong(KeySplitTunnelSyncedUpdatedAt, state.updatedAtEpochMs)
        putDomainAtoms(editor, KeySplitTunnelExcludeDomains, state.excludeDomains)
        putDomainAtoms(editor, KeySplitTunnelIncludeDomains, state.includeDomains)
        editor.apply()
    }

    /** Transactional whole-contour write of the redesigned split tunneling
     * apply step. Everything lands in one editor batch so the change listener
     * collapses into a single debounced tunnel rebuild; the sync mirror is
     * dirtied once because the modes and lists are account-owned content. */
    fun writeSplitTunnelContourState(
        appsEnabled: Boolean,
        appsMode: SplitTunnelMode,
        domainsEnabled: Boolean,
        domainsMode: SplitTunnelMode,
        exclusions: Set<String>,
        inclusions: Set<String>,
        excludeDomainAtoms: List<String>?,
        includeDomainAtoms: List<String>?,
        countryPresetEnabled: Boolean,
        domainBypassEnabled: Boolean,
    ) {
        val editor = preferences.edit()
            .putBoolean(KeySplitTunnelAppsEnabled, appsEnabled)
            .putString(KeySplitTunnelAppsMode, appsMode.name)
            .putBoolean(KeySplitTunnelDomainsEnabled, domainsEnabled)
            .putString(KeySplitTunnelDomainsMode, domainsMode.name)
            // the legacy unified fields follow the domains contour so a
            // rollback install still reads a coherent whole state
            .putBoolean(KeySplitTunnelEnabled, appsEnabled || domainsEnabled)
            .putString(KeySplitTunnelMode, domainsMode.name)
            .putStringSet(KeySplitTunnelExclusions, exclusions - ownPackageName)
            .putStringSet(KeySplitTunnelInclusions, inclusions - ownPackageName)
            .putBoolean(KeyCountryPresetEnabled, countryPresetEnabled)
            .putBoolean(KeyDomainBypassEnabled, domainBypassEnabled)
        putDomainAtoms(editor, KeySplitTunnelExcludeDomains, excludeDomainAtoms)
        putDomainAtoms(editor, KeySplitTunnelIncludeDomains, includeDomainAtoms)
        editor.apply()
        markSplitTunnelLocalEdited()
    }

    fun markSplitTunnelSynced(updatedAtEpochMs: Long) {
        preferences.edit()
            .putLong(KeySplitTunnelLocalUpdatedAt, updatedAtEpochMs)
            .putLong(KeySplitTunnelSyncedUpdatedAt, updatedAtEpochMs)
            .apply()
    }

    private fun markSplitTunnelLocalEdited() {
        preferences.edit().putLong(KeySplitTunnelLocalUpdatedAt, System.currentTimeMillis()).apply()
    }

    private fun putDomainAtoms(editor: SharedPreferences.Editor, key: String, atoms: List<String>?) {
        if (atoms == null) editor.remove(key) else editor.putString(key, atoms.joinToString("\n"))
    }

    fun splitTunnelEnabled(): Boolean = preferences.getBoolean(KeySplitTunnelEnabled, false)

    fun registerSplitTunnelChangeListener(onChanged: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in SplitTunnelPreferenceKeys) onChanged()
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

    fun setDnsFilterEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyDnsFilterEnabled, enabled).apply()
    }

    fun dnsFilterEnabled(): Boolean = preferences.getBoolean(KeyDnsFilterEnabled, true)

    fun setDnsFilterAdsTrackersEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyDnsFilterAdsTrackersEnabled, enabled).apply()
    }

    fun dnsFilterAdsTrackersEnabled(): Boolean = preferences.getBoolean(KeyDnsFilterAdsTrackersEnabled, true)

    fun setDnsFilterThreatsEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyDnsFilterThreatsEnabled, enabled).apply()
    }

    fun dnsFilterThreatsEnabled(): Boolean = preferences.getBoolean(KeyDnsFilterThreatsEnabled, true)

    fun dnsFilterAllowlist(): List<String> =
        preferences.getString(KeyDnsFilterAllowlist, null)
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
            .orEmpty()

    fun setDnsFilterAllowlist(atoms: List<String>) {
        preferences.edit().putString(KeyDnsFilterAllowlist, atoms.joinToString("\n")).apply()
    }

    fun dnsFilterConfig(): DnsFilterConfig = DnsFilterConfig(
        enabled = dnsFilterEnabled(),
        blockAdsTrackers = dnsFilterAdsTrackersEnabled(),
        blockThreats = dnsFilterThreatsEnabled(),
        allowlist = dnsFilterAllowlist(),
    )

    fun registerDnsFilterChangeListener(onChanged: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in DnsFilterPreferenceKeys) onChanged()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun setKillSwitchEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KeyKillSwitchEnabled, enabled).apply()
    }

    fun killSwitchEnabled(): Boolean = preferences.getBoolean(KeyKillSwitchEnabled, false)

    /** Last lockdown state observed by the running VPN service. The system only
     *  answers isLockdownEnabled() on a live service instance, so the UI falls
     *  back to this cached copy while the tunnel is down; the value is refreshed
     *  on every interface establishment. */
    fun lastKnownHardLockdown(): Boolean? =
        if (preferences.contains(KeyLastKnownHardLockdown)) {
            preferences.getBoolean(KeyLastKnownHardLockdown, false)
        } else {
            null
        }

    fun setLastKnownHardLockdown(enabled: Boolean) {
        preferences.edit().putBoolean(KeyLastKnownHardLockdown, enabled).apply()
    }

    /** Last always-on state observed by the running VPN service, cached for the
     *  same reason as the lockdown copy: isAlwaysOn() only answers on a live
     *  service instance. */
    fun lastKnownAlwaysOn(): Boolean? =
        if (preferences.contains(KeyLastKnownAlwaysOn)) {
            preferences.getBoolean(KeyLastKnownAlwaysOn, false)
        } else {
            null
        }

    fun setLastKnownAlwaysOn(enabled: Boolean) {
        preferences.edit().putBoolean(KeyLastKnownAlwaysOn, enabled).apply()
    }

    fun alwaysOnHintDismissCount(): Int = preferences.getInt(KeyAlwaysOnHintDismissCount, 0)

    fun alwaysOnHintLastDismissAt(): Long = preferences.getLong(KeyAlwaysOnHintLastDismissAt, 0L)

    fun noteAlwaysOnHintDismissed(nowEpochMs: Long) {
        preferences.edit()
            .putInt(KeyAlwaysOnHintDismissCount, alwaysOnHintDismissCount() + 1)
            .putLong(KeyAlwaysOnHintLastDismissAt, nowEpochMs)
            .apply()
    }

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

    /** Last foreground migration refresh started for additive lane CONNECT
     *  telemetry. Unlike the ordinary six-hour gate, this cadence exists so an
     *  app update can fetch the newly meaningful marker promptly while repeated
     *  foreground re-entry cannot hammer the subscription endpoint before the
     *  server/probe chain catches up. */
    fun laneConnectTelemetryMigrationAttemptAt(): Long =
        preferences.getLong(KeyLaneConnectTelemetryMigrationAttemptAt, 0L)

    fun setLaneConnectTelemetryMigrationAttemptAt(epochMs: Long) {
        preferences.edit().putLong(KeyLaneConnectTelemetryMigrationAttemptAt, epochMs).apply()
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

    /** Time-bounded consent for the vkturn relay transport. The consent is
     *  granted contextually — when every regular transport has failed — and
     *  expires after VkturnConsentPolicy.ConsentValidityMs; the transport
     *  never engages on a stored permanent opt-in. The legacy boolean is
     *  migrated once into a fresh grant window: a user who already accepted
     *  the risks keeps the feature for one validity period, then re-confirms
     *  at the next incident like everyone else. */
    fun vkturnConsentExpiresAtMs(nowEpochMs: Long): Long {
        val stored = preferences.getLong(KeyVkturnConsentExpiresAt, 0L)
        if (stored > 0L) return stored
        if (!preferences.getBoolean(KeyVkturnOptIn, false)) return 0L
        val migrated = ing.plexus.vpn.core.control.VkturnConsentPolicy.consentExpiryFor(nowEpochMs)
        preferences.edit()
            .remove(KeyVkturnOptIn)
            .putLong(KeyVkturnConsentExpiresAt, migrated)
            .apply()
        return migrated
    }

    fun vkturnConsentValid(nowEpochMs: Long): Boolean =
        ing.plexus.vpn.core.control.VkturnConsentPolicy.consentValid(
            vkturnConsentExpiresAtMs(nowEpochMs), nowEpochMs)

    fun grantVkturnConsent(nowEpochMs: Long) {
        preferences.edit()
            .putLong(KeyVkturnConsentExpiresAt,
                ing.plexus.vpn.core.control.VkturnConsentPolicy.consentExpiryFor(nowEpochMs))
            .remove(KeyVkturnConsentDeclinedAt)
            .remove(KeyVkturnConsentPendingSince)
            .apply()
    }

    fun revokeVkturnConsent() {
        preferences.edit()
            .remove(KeyVkturnConsentExpiresAt)
            .remove(KeyVkturnConsentPendingSince)
            .apply()
    }

    /** The most recent contextual-prompt decline instant, or 0. */
    fun vkturnConsentDeclinedAtMs(): Long = preferences.getLong(KeyVkturnConsentDeclinedAt, 0L)

    fun markVkturnConsentDeclined(nowEpochMs: Long) {
        preferences.edit()
            .putLong(KeyVkturnConsentDeclinedAt, nowEpochMs)
            .remove(KeyVkturnConsentPendingSince)
            .apply()
    }

    fun vkturnConsentDeclineCooldownActive(nowEpochMs: Long): Boolean =
        ing.plexus.vpn.core.control.VkturnConsentPolicy.declineCooldownActive(
            vkturnConsentDeclinedAtMs(), nowEpochMs)

    /** Incident marker written by the service when a total connect failure
     *  leaves the unconsented reserve as the only untried path. The activity
     *  surfaces the consent decision while the marker stands; success,
     *  consent and decline all clear it. */
    fun vkturnConsentPendingSinceMs(): Long = preferences.getLong(KeyVkturnConsentPendingSince, 0L)

    fun markVkturnConsentPending(nowEpochMs: Long) {
        if (preferences.getLong(KeyVkturnConsentPendingSince, 0L) > 0L) return
        preferences.edit().putLong(KeyVkturnConsentPendingSince, nowEpochMs).apply()
    }

    fun clearVkturnConsentPending() {
        preferences.edit().remove(KeyVkturnConsentPendingSince).apply()
    }

    /** Explicit opt-in for coarse availability reporting. Default off: the
     *  zero-telemetry baseline only changes when the user flips this switch
     *  after reading what exactly leaves the device. */
    fun availabilityReportingEnabled(): Boolean =
        preferences.getBoolean(KeyAvailabilityReportingEnabled, false)

    fun setAvailabilityReportingEnabled(enabled: Boolean) {
        preferences.edit()
            .putBoolean(KeyAvailabilityReportingEnabled, enabled)
            .putBoolean(KeyAvailabilityReportingInteracted, true)
            .apply()
    }

    /** Explicit user choice about availability reporting (the settings toggle
     *  or the prompt's enable action). Once made, the opt-in prompt is never
     *  needed again — the user demonstrably knows the feature exists. */
    fun availabilityReportingInteracted(): Boolean =
        preferences.getBoolean(KeyAvailabilityReportingInteracted, false)

    /** Cold launches of the main activity, used by owner-approved one-time
     *  prompts that should not fire on the very first run. */
    fun incrementAppLaunchCount(): Int {
        val next = preferences.getInt(KeyAppLaunchCount, 0) + 1
        preferences.edit().putInt(KeyAppLaunchCount, next).apply()
        return next
    }

    fun appLaunchCount(): Int = preferences.getInt(KeyAppLaunchCount, 0)

    fun availabilityPromptShownCount(): Int = preferences.getInt(KeyAvailabilityPromptShownCount, 0)

    fun availabilityPromptLastShownAtMs(): Long = preferences.getLong(KeyAvailabilityPromptLastShownAt, 0L)

    fun recordAvailabilityPromptShown(nowMs: Long) {
        preferences.edit()
            .putInt(KeyAvailabilityPromptShownCount, availabilityPromptShownCount() + 1)
            .putLong(KeyAvailabilityPromptLastShownAt, nowMs)
            .apply()
    }

    /** Whether the experimental settings section has been revealed
     *  (long-press on the version row). */
    fun showConnectionRoute(): Boolean = preferences.getBoolean(KeyShowConnectionRoute, false)

    fun setShowConnectionRoute(show: Boolean) {
        preferences.edit().putBoolean(KeyShowConnectionRoute, show).apply()
    }

    fun experimentalRevealed(): Boolean = preferences.getBoolean(KeyExperimentalRevealed, false)

    fun setExperimentalRevealed(revealed: Boolean) {
        preferences.edit().putBoolean(KeyExperimentalRevealed, revealed).apply()
    }

    companion object {
        private const val PreferencesName = "vpn_settings"
        private const val KeyThemeMode = "theme_mode"
        private const val KeyEndpointUseCounts = "endpoint_use_counts"
        private const val KeyLanguage = "language"
        private const val KeySplitTunnelEnabled = "split_tunnel_enabled"
        private const val KeySplitTunnelAppsEnabled = "split_tunnel_apps_enabled"
        private const val KeySplitTunnelAppsMode = "split_tunnel_apps_mode"
        private const val KeySplitTunnelDomainsEnabled = "split_tunnel_domains_enabled"
        private const val KeySplitTunnelDomainsMode = "split_tunnel_domains_mode"
        private const val KeySplitTunnelExclusions = "split_tunnel_exclusions"
        private const val KeySplitTunnelInclusions = "split_tunnel_inclusions"
        private const val KeySplitTunnelMode = "split_tunnel_mode"
        private const val KeySplitTunnelExcludeDomains = "split_tunnel_exclude_domains"
        private const val KeySplitTunnelIncludeDomains = "split_tunnel_include_domains"
        private const val KeySplitTunnelSyncEnabled = "split_tunnel_sync_enabled"
        private const val KeySplitTunnelLocalUpdatedAt = "split_tunnel_local_updated_at"
        private const val KeySplitTunnelSyncedUpdatedAt = "split_tunnel_synced_updated_at"
        private const val KeyDomainBypassEnabled = "domain_bypass_enabled"
        private const val KeyCountryPresetEnabled = "country_preset_enabled"
        private const val KeyKillSwitchEnabled = "kill_switch_enabled"
        private const val KeyLastKnownHardLockdown = "last_known_hard_lockdown"
        private const val KeyLastKnownAlwaysOn = "last_known_always_on"
        private const val KeyAlwaysOnHintDismissCount = "always_on_hint_dismiss_count"
        private const val KeyAlwaysOnHintLastDismissAt = "always_on_hint_last_dismiss_at"
        private const val KeyDnsFilterEnabled = "dns_filter_enabled"
        private const val KeyDnsFilterAdsTrackersEnabled = "dns_filter_ads_trackers_enabled"
        private const val KeyDnsFilterThreatsEnabled = "dns_filter_threats_enabled"
        private const val KeyDnsFilterAllowlist = "dns_filter_allowlist"
        private const val KeyVpnDesiredConnected = "vpn_desired_connected"
        private const val KeyVpnDesiredConnectedAt = "vpn_desired_connected_at"
        private const val KeyVpnSessionWasConnected = "vpn_session_was_connected"
        private const val KeyVpnPauseUntil = "vpn_pause_until"
        private const val KeyAutomaticSubscriptionRefreshAttemptAt = "automatic_subscription_refresh_attempt_at"
        private const val KeyLaneConnectTelemetryMigrationAttemptAt = "lane_connect_telemetry_migration_attempt_at"
        private const val KeyVkturnOptIn = "vkturn_opt_in"
        private const val KeyVkturnConsentExpiresAt = "vkturn_consent_expires_at"
        private const val KeyVkturnConsentDeclinedAt = "vkturn_consent_declined_at"
        private const val KeyVkturnConsentPendingSince = "vkturn_consent_pending_since"
        private const val KeyExperimentalRevealed = "experimental_revealed"
        private const val KeyShowConnectionRoute = "show_connection_route"
        private const val KeyAvailabilityReportingEnabled = "availability_reporting_enabled"
        private const val KeyAvailabilityReportingInteracted = "availability_reporting_interacted"
        private const val KeyAvailabilityPromptShownCount = "availability_prompt_shown_count"
        private const val KeyAvailabilityPromptLastShownAt = "availability_prompt_last_shown_at"
        private const val KeyAppLaunchCount = "app_launch_count"
        private const val KeyNightSaverEnabled = "night_saver_enabled"
        private const val KeyNightSaverStartMinute = "night_saver_start_minute"
        private const val KeyNightSaverEndMinute = "night_saver_end_minute"
        private const val KeyNightSaverTrafficLimitEnabled = "night_saver_traffic_limit_enabled"
        private const val KeyNightSaverAllowedApps = "night_saver_allowed_apps"
        private val SplitTunnelPreferenceKeys = setOf(
            KeySplitTunnelEnabled,
            KeySplitTunnelAppsEnabled,
            KeySplitTunnelAppsMode,
            KeySplitTunnelDomainsEnabled,
            KeySplitTunnelDomainsMode,
            KeySplitTunnelExclusions,
            KeySplitTunnelInclusions,
            KeySplitTunnelMode,
            KeySplitTunnelExcludeDomains,
            KeySplitTunnelIncludeDomains,
        )
        private val DnsFilterPreferenceKeys = setOf(
            KeyDnsFilterEnabled,
            KeyDnsFilterAdsTrackersEnabled,
            KeyDnsFilterThreatsEnabled,
            KeyDnsFilterAllowlist,
        )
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
