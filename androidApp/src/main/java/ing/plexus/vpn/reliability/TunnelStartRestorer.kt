package ing.plexus.vpn.reliability

import android.content.Context
import android.telephony.TelephonyManager
import ing.plexus.vpn.core.control.TransportFailoverPolicy
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.settings.VpnSettingsStore
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.ui.CountryBypassPresets
import ing.plexus.vpn.vpn.PendingTunnelStart

/** Rebuilds the memory-only tunnel handoff from the encrypted subscription after
 * Android restarted or recreated the app process. Endpoint credentials stay inside
 * the same process exactly as in the explicit user-connect path; they are never
 * put into intents, jobs, diagnostics or plaintext preferences. */
object TunnelStartRestorer {
    fun pendingStart(context: Context): PendingTunnelStart? {
        val snapshot = runCatching { EncryptedSubscriptionStore(context).load() }.getOrNull() ?: return null
        val usableEndpoints = snapshot.endpoints.filter { it.protocol != TransportProtocol.Unsupported }
        if (usableEndpoints.isEmpty()) return null
        val plan = TransportFailoverPolicy.plan(
            endpoints = usableEndpoints,
            preferredEndpointId = snapshot.selectedEndpointId,
            currentEndpointId = null,
        )
        val preferredEndpointId = plan.preferredEndpointId ?: plan.endpoints.firstOrNull()?.id ?: return null
        val settingsStore = VpnSettingsStore(context)
        val countryIso = runCatching {
            context.getSystemService(TelephonyManager::class.java)?.networkCountryIso
                ?.trim()?.lowercase()?.takeIf { it.length == 2 }
        }.getOrNull()
        val splitTunnelMode = settingsStore.splitTunnelMode()
        val splitTunnelDomains = when (splitTunnelMode) {
            SplitTunnelMode.Include -> settingsStore.splitTunnelIncludeDomainAtoms().orEmpty()
            SplitTunnelMode.Exclude -> settingsStore.splitTunnelExcludeDomainAtoms()
                ?: CountryBypassPresets.effectiveDomainBypass(
                    snapshot.bypassDomains,
                    countryIso,
                    settingsStore.domainBypassEnabled(),
                    snapshot.bypassV2,
                )
        }
        return PendingTunnelStart(
            preferredEndpointId = preferredEndpointId,
            endpoints = usableEndpoints,
            bypassDomains = splitTunnelDomains,
            splitTunnelMode = splitTunnelMode,
        )
    }
}
