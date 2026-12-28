package ing.plexus.vpn.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.auth.VpnAuthClient
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.ui.CountryBypassPresets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Split tunneling owner: the staged contour draft, its mutations, the
 * transactional apply and the account-sync reconciliation — everything the
 * redesigned contour screen drives. Extracted from the activity so the
 * editing session semantics (staged writes, one tunnel restart per apply,
 * trailing-debounce upload, last-write-wins reconciliation) live in one
 * testable place.
 *
 * The local mirror in [VpnSettingsStore] stays the routing authority on the
 * device; account sync only reconciles into/out of it. Compose state is
 * deliberate: the controller is created once per activity and its draft and
 * sync flags render directly in the contour screen. */
class SplitTunnelController(
    private val scope: CoroutineScope,
    private val settingsStore: VpnSettingsStore,
    private val authClient: VpnAuthClient,
    private val authSignedIn: () -> Boolean,
    private val subscriptionProvider: () -> SubscriptionSnapshot?,
    private val networkCountryIso: () -> String?,
    /** Fired after every write to the routing authority, so the activity can
     *  re-mirror the store into its UI state and refresh the pending tunnel
     *  route. */
    private val onStoreStateChanged: () -> Unit,
    /** Fired when an apply is rejected because an enabled include contour
     *  would be empty — the activity owns the toast. */
    private val onInvalidApply: () -> Unit,
) {
    /** Staged contour configuration of the redesigned split tunneling screen.
     * Edits never write the routing authority (the prefs store) directly:
     * they accumulate here so a multi-tap editing session restarts the tunnel
     * once, when the user confirms with the apply banner or leaves the
     * screen. A null draft means no staged session. */
    data class Draft(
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

    var draft by mutableStateOf<Draft?>(null)
        private set
    var syncBusy by mutableStateOf(false)
        private set
    var syncError by mutableStateOf(false)
        private set
    var conflictState by mutableStateOf<VpnAuthClient.SplitTunnelAccountState?>(null)
        private set
    var domainBypassSaveError by mutableStateOf(false)
        private set

    private var uploadJob: Job? = null

    // ---- draft lifecycle ----

    fun snapshot() = Draft(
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

    fun editing(): Draft = draft ?: snapshot()

    fun updateDraft(transform: (Draft) -> Draft) {
        draft = transform(editing())
    }

    fun applyPendingNow(): Boolean =
        draft != null && draft != snapshot()

    /** The staged write: one transactional store update, so the service's
     * debounced rebuild restarts the tunnel exactly once per apply. Sync
     * uploads ride the usual trailing debounce afterwards. */
    fun applyDraft() {
        val current = draft ?: return
        val appsInvalid = current.appsEnabled &&
            current.appsMode == SplitTunnelMode.Include && current.inclusions.isEmpty()
        val domainsInvalid = current.domainsEnabled &&
            current.domainsMode == SplitTunnelMode.Include && current.includeDomainAtoms.orEmpty().isEmpty()
        if (current != snapshot() && (appsInvalid || domainsInvalid)) {
            onInvalidApply()
            return
        }
        if (current != snapshot()) {
            settingsStore.writeSplitTunnelContourState(
                appsEnabled = current.appsEnabled,
                appsMode = current.appsMode,
                domainsEnabled = current.domainsEnabled,
                domainsMode = current.domainsMode,
                exclusions = current.exclusions,
                inclusions = current.inclusions,
                excludeDomainAtoms = current.excludeDomainAtoms,
                includeDomainAtoms = current.includeDomainAtoms,
                countryPresetEnabled = current.countryPresetEnabled,
                domainBypassEnabled = current.domainBypassEnabled,
            )
        }
        draft = null
        onStoreStateChanged()
        scheduleUpload()
    }

    // ---- draft mutations (redesigned contour screen) ----

    fun draftSetAppsEnabled(enabled: Boolean) =
        updateDraft { it.copy(appsEnabled = enabled) }

    fun draftSetDomainsEnabled(enabled: Boolean) =
        updateDraft { it.copy(domainsEnabled = enabled) }

    fun draftSetAppsMode(mode: SplitTunnelMode) =
        updateDraft { it.copy(appsMode = mode) }

    fun draftSetDomainsMode(mode: SplitTunnelMode) =
        updateDraft { it.copy(domainsMode = mode) }

    fun draftToggleApp(mode: SplitTunnelMode, packageName: String, selected: Boolean) =
        updateDraft { current ->
            when (mode) {
                SplitTunnelMode.Exclude -> current.copy(
                    exclusions = if (selected) current.exclusions + packageName else current.exclusions - packageName,
                )
                SplitTunnelMode.Include -> current.copy(
                    inclusions = if (selected) current.inclusions + packageName else current.inclusions - packageName,
                )
            }
        }

    /** The apps preset unions its catalog packages into the draft exclusions
     * exactly like the legacy immediate write did; unchecking subtracts them
     * again, and a hand-toggled overlap stays wherever the user put it. */
    fun draftSetCountryPreset(enabled: Boolean) {
        val packages = CountryBypassPresets.catalogFor(networkCountryIso()).orEmpty()
        updateDraft { current ->
            current.copy(
                countryPresetEnabled = enabled,
                appsEnabled = enabled || current.appsEnabled,
                exclusions = if (enabled) current.exclusions + packages else current.exclusions - packages,
            )
        }
    }

    /** The domain preset is a pure gate over automatic catalog atoms — never
     * an import. Flipping it rewrites nothing: while the manual list stays
     * null the effective set simply gains or loses the catalog contribution,
     * and a materialized manual list already overrides the catalog either
     * way. List edits materialize through the add/remove paths instead. */
    fun draftSetDomainBypass(enabled: Boolean) {
        updateDraft { current -> current.copy(domainBypassEnabled = enabled) }
    }

    /** Bulk paste editor save — the window the owner asked to keep alongside
     * the inline list. Validates exactly like the legacy save did; the atoms
     * land in the draft and apply with everything else. */
    fun draftSaveDomainRules(mode: SplitTunnelMode, raw: String): Boolean {
        val atoms = normalizeBypassInput(raw)
        if (!validAtoms(atoms)) {
            domainBypassSaveError = true
            return false
        }
        domainBypassSaveError = false
        updateDraft { current ->
            if (mode == SplitTunnelMode.Include) {
                current.copy(includeDomainAtoms = atoms)
            } else {
                current.copy(excludeDomainAtoms = atoms)
            }
        }
        return true
    }

    /** Inline single-atom add of the redesigned domain list. The first manual
     * edit on a catalog-only (null) exclusion list materializes the catalog
     * into the manual atoms so adding one row never silently drops the
     * region's anti-blocking bypass. */
    fun draftAddDomainAtom(raw: String): Boolean {
        val atoms = normalizeBypassInput(raw)
        if (atoms.size != 1 || !validAtoms(atoms)) {
            domainBypassSaveError = true
            return false
        }
        val atom = atoms.first()
        domainBypassSaveError = false
        updateDraft { current ->
            if (current.domainsMode == SplitTunnelMode.Include) {
                val existing = current.includeDomainAtoms.orEmpty()
                if (atom in existing) current else current.copy(includeDomainAtoms = listOf(atom) + existing)
            } else {
                val existing = current.excludeDomainAtoms ?: effectiveDomains(SplitTunnelMode.Exclude)
                if (atom in existing) {
                    current.copy(excludeDomainAtoms = existing)
                } else {
                    current.copy(excludeDomainAtoms = listOf(atom) + existing)
                }
            }
        }
        return true
    }

    fun draftRemoveDomainAtom(displayAtom: String) {
        val atom = rawBypassAtom(displayAtom)
        updateDraft { current ->
            if (current.domainsMode == SplitTunnelMode.Include) {
                current.copy(includeDomainAtoms = current.includeDomainAtoms.orEmpty() - atom)
            } else {
                val existing = current.excludeDomainAtoms ?: effectiveDomains(SplitTunnelMode.Exclude)
                current.copy(excludeDomainAtoms = existing - atom)
            }
        }
    }

    // ---- effective routing state ----

    /** The local mirror is the routing authority on this device. Account sync
     * only reconciles into/out of it; the tunnel never branches on subscription
     * metadata directly. Null exclusion atoms mean the legacy server/catalog
     * behavior still applies for installations that never edited the list. */
    fun effectiveDomains(mode: SplitTunnelMode = settingsStore.splitTunnelDomainsMode()): List<String> {
        if (mode == SplitTunnelMode.Include) return settingsStore.splitTunnelIncludeDomainAtoms().orEmpty()
        settingsStore.splitTunnelExcludeDomainAtoms()?.let { return it }
        val current = subscriptionProvider()
        return CountryBypassPresets.effectiveDomainBypass(
            current?.bypassDomains.orEmpty(),
            networkCountryIso(),
            settingsStore.domainBypassEnabled(),
            current?.bypassV2,
        )
    }

    /** The xray compiler input of the domains contour. The compiler still
     * takes a single mode: exclusion atoms compile direction overrides,
     * inclusion mode adds the terminal direct catch-all. A disabled contour
     * compiles no domain rules at all, and inclusion with an empty list can
     * never compile either — the catch-all would turn the whole tunnel into
     * a pass-through, so the contour degrades to no rules instead. */
    fun domainCompileInput(): Pair<List<String>, SplitTunnelMode> {
        val domainsEnabled = settingsStore.splitTunnelDomainsEnabled()
        val domainsMode = settingsStore.splitTunnelDomainsMode()
        val atoms = if (domainsEnabled) effectiveDomains(domainsMode) else emptyList()
        val noOp = !domainsEnabled || (domainsMode == SplitTunnelMode.Include && atoms.isEmpty())
        return (if (noOp) emptyList() else atoms) to (if (noOp) SplitTunnelMode.Exclude else domainsMode)
    }

    fun localState(): SplitTunnelV3 = SplitTunnelV3(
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

    // ---- account sync ----

    /** User edits upload in a trailing debounce: app-picker multi-select must
     * not turn into one whole-state write per tap. */
    fun scheduleUpload() {
        if (!settingsStore.splitTunnelSyncEnabled() || !authSignedIn()) return
        uploadJob?.cancel()
        uploadJob = scope.launch {
            delay(UploadDebounceMs)
            uploadLocalState(syncEnabled = true)
        }
    }

    suspend fun uploadLocalState(syncEnabled: Boolean): Boolean {
        val local = localState()
        if (local.mode == SplitTunnelMode.Include && local.includeDomains.isNullOrEmpty() && local.includeApps.isEmpty()) {
            syncError = true
            return false
        }
        val written = withContext(Dispatchers.IO) {
            authClient.writeSplitTunnel(local, syncEnabled)
        } ?: run {
            syncError = true
            return false
        }
        if (settingsStore.splitTunnelLocalUpdatedAt() == local.updatedAtEpochMs) {
            settingsStore.applySyncedSplitTunnelState(written.asV3(), syncEnabled = written.syncEnabled)
            onStoreStateChanged()
        }
        syncError = false
        return true
    }

    fun applyRemoteState(remote: VpnAuthClient.SplitTunnelAccountState) {
        draft = null
        settingsStore.applySyncedSplitTunnelState(remote.asV3(), syncEnabled = remote.syncEnabled)
        syncError = false
        onStoreStateChanged()
    }

    /** Initial opt-in is the only interactive conflict point. Afterwards the
     * account contract is deliberately last-write-wins and reconciliation is
     * automatic; asking on every subscription refresh would make multi-device
     * use impossible. */
    fun setSyncEnabled(enabled: Boolean) {
        if (syncBusy) return
        if (!enabled) {
            settingsStore.setSplitTunnelSyncEnabled(false)
            onStoreStateChanged()
            scope.launch { uploadLocalState(syncEnabled = false) }
            return
        }
        if (!authSignedIn()) {
            syncError = true
            return
        }
        syncBusy = true
        syncError = false
        scope.launch {
            val remote = withContext(Dispatchers.IO) { authClient.splitTunnel() }
            if (remote == null) {
                syncError = true
            } else {
                val local = localState()
                val remoteV3 = remote.asV3()
                when {
                    remote.updatedAtEpochMs <= 0L -> {
                        uploadLocalState(syncEnabled = true)
                    }
                    !hasLocalSetup() || sameContent(local, remoteV3) -> {
                        applyRemoteState(remote.copy(syncEnabled = true))
                        if (!remote.syncEnabled) uploadLocalState(syncEnabled = true)
                    }
                    else -> conflictState = remote
                }
            }
            syncBusy = false
        }
    }

    fun dismissConflict() {
        conflictState = null
    }

    fun resolveConflict(download: Boolean) {
        val remote = conflictState ?: return
        conflictState = null
        syncBusy = true
        scope.launch {
            if (download) {
                applyRemoteState(remote.copy(syncEnabled = true))
                if (!remote.syncEnabled) uploadLocalState(syncEnabled = true)
            } else {
                uploadLocalState(syncEnabled = true)
            }
            syncBusy = false
        }
    }

    /** Ordinary synchronization after opt-in. Local wall-clock edit times are
     * never compared with the server clock: a dirty local mirror uploads, and
     * otherwise an account revision different from the last synced one
     * downloads. If two dirty devices race, the later PUT is literally the
     * server-side last write and therefore wins. */
    fun reconcile() {
        if (!settingsStore.splitTunnelSyncEnabled() || !authSignedIn() || syncBusy) return
        scope.launch {
            val remote = withContext(Dispatchers.IO) { authClient.splitTunnel() }
                ?: subscriptionProvider()?.splitTunnel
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
                dirty -> uploadLocalState(syncEnabled = true)
                remote != null && remote.updatedAtEpochMs != settingsStore.splitTunnelSyncedUpdatedAt() ->
                    applyRemoteState(remote)
            }
        }
    }

    private fun hasLocalSetup(): Boolean =
        settingsStore.splitTunnelLocalUpdatedAt() > 0L ||
            settingsStore.splitTunnelMode() == SplitTunnelMode.Include ||
            settingsStore.splitTunnelExclusions().isNotEmpty() ||
            settingsStore.splitTunnelInclusions().isNotEmpty() ||
            settingsStore.splitTunnelExcludeDomainAtoms() != null ||
            settingsStore.splitTunnelIncludeDomainAtoms() != null

    companion object {
        private const val UploadDebounceMs = 900L

        private val atomPattern = Regex("(domain:|geosite:|geoip:|full:|keyword:)?[a-z0-9*_.-]+")

        fun validAtoms(atoms: List<String>): Boolean =
            atoms.size <= 100 && atoms.all { it.length <= 120 && atomPattern.matches(it) }

        fun sameContent(first: SplitTunnelV3, second: SplitTunnelV3): Boolean =
            first.mode == second.mode &&
                first.effectiveAppMode == second.effectiveAppMode &&
                first.effectiveDomainMode == second.effectiveDomainMode &&
                first.excludeDomains == second.excludeDomains &&
                first.includeDomains == second.includeDomains &&
                first.excludeApps.toSet() == second.excludeApps.toSet() &&
                first.includeApps.toSet() == second.includeApps.toSet()

        /** Presentation-only rendering of a bypass atom: bare atoms gain the
         * wildcard prefix users recognize from other software, punycode segments
         * decode to their unicode zone. The tunnel compiler keeps consuming the
         * untouched atoms — this transform exists exclusively for the rules dialog. */
        fun displayableBypassAtom(atom: String): String {
            if (atom.contains(":")) {
                return atom // domain:/geoip:-prefixed atoms are already explicit notation
            }
            val decoded = runCatching { java.net.IDN.toUnicode(atom) }.getOrDefault(atom)
            return "*.$decoded"
        }

        /** Inverse of [displayableBypassAtom] for edit callbacks: the inline list
         * renders decorated atoms, removals must strip the wildcard prefix and
         * re-encode unicode zones to the stored punycode form. */
        fun rawBypassAtom(display: String): String {
            if (display.contains(":")) return display
            val bare = display.removePrefix("*.")
            return runCatching { java.net.IDN.toASCII(bare) }.getOrDefault(bare)
        }

        /** Converts user-facing wildcard/unicode domain text back into the xray atom
         * form the server validates. `*.ru` and `ru` are the same atom; Cyrillic
         * zones are encoded back to punycode before the PATCH. */
        fun normalizeBypassAtomInput(entry: String): String {
            val withoutWildcard = entry.trim().removePrefix("*.")
            val prefixes = listOf("domain:", "geosite:", "geoip:", "full:", "keyword:")
            val prefix = prefixes.firstOrNull { withoutWildcard.startsWith(it) }.orEmpty()
            val value = withoutWildcard.removePrefix(prefix)
            val ascii = runCatching { java.net.IDN.toASCII(value) }.getOrDefault(value)
            return (prefix + ascii).lowercase()
        }

        fun normalizeBypassInput(raw: String): List<String> =
            raw.lineSequence()
                .map { it.substringBefore('#') }
                .joinToString(" ")
                .split(Regex("""[,;\s]+"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map(::normalizeBypassAtomInput)
    }
}
