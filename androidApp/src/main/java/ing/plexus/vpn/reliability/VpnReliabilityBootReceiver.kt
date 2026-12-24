package ing.plexus.vpn.reliability

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ing.plexus.vpn.settings.VpnSettingsStore

class VpnReliabilityBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        VpnProcessDeathRecorder.recordNewDeaths(context)
        VpnReliabilityController.syncReliabilitySchedulers(context)
        if (VpnSettingsStore(context).vpnDesiredConnected()) {
            VpnReliabilityScheduler.scheduleRestore(context, BootRestoreDelayMs)
        }
    }

    private companion object {
        private const val BootRestoreDelayMs = 15_000L
    }
}
