package ing.plexus.vpn

import android.app.Application
import android.os.Handler
import android.os.Looper
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.reliability.ProcessBirthRestoreTrigger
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
        // A VPN service cannot outlive the process that owns it, so every
        // process birth while durable intent says "connected" is itself the
        // earliest possible restoration trigger. Field evidence on Motorola
        // showed the process being recreated within seconds while the tunnel
        // waited minutes for a sticky/job/deadman wakeup. Posting rather than
        // evaluating inline keeps a birth caused by the VPN service start
        // ordered after that service's own creation transaction.
        val mainHandler = Handler(Looper.getMainLooper())
        ProcessBirthRestoreTrigger(
            post = { action -> mainHandler.post(action) },
            evaluate = { source -> VpnReliabilityController.evaluate(this, source) },
        ).enqueue()
    }
}
