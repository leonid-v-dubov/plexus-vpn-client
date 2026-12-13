package ing.plexus.vpn

import android.app.Application
import ing.plexus.vpn.reliability.VpnProcessDeathRecorder
import ing.plexus.vpn.reliability.VpnReliabilityController

class PlexusVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        VpnProcessDeathRecorder.recordNewDeaths(this)
        VpnReliabilityController.syncWatchdog(this)
    }
}
