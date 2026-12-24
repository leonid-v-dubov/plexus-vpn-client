package ing.plexus.vpn

import android.app.Application
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.reliability.VpnProcessDeathRecorder
import ing.plexus.vpn.reliability.VpnReliabilityController

class PlexusVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // First executable breadcrumb of every process birth. Phantom-restart
        // forensics hinge on it: the platform records service restarts on its
        // own side, so only this line proves the process really ran.
        DiagnosticLog(this).basic("application.create")
        VpnProcessDeathRecorder.recordNewDeaths(this)
        VpnReliabilityController.syncReliabilitySchedulers(this)
    }
}
