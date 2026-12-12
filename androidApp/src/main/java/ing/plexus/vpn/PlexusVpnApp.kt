package ing.plexus.vpn

import android.app.Application
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import ing.plexus.vpn.reliability.VpnProcessDeathRecorder
import ing.plexus.vpn.reliability.VpnReliabilityController

class PlexusVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        VpnProcessDeathRecorder.recordNewDeaths(this)
        VpnReliabilityController.syncWatchdog(this)
        ReleasePushSubscription.subscribe(this)
    }
}

/** Topic subscription is local-only: release pushes are broadcast to the full flavor without
 * enrolling device tokens in any Plexus-side registry. */
object ReleasePushSubscription {
    private const val ReleaseTopic = "vpn-release-full"

    fun subscribe(context: Context) {
        if (BuildConfig.FLAVOR != "full") return
        // Side-by-side debug packages have no Firebase client configuration.
        if (FirebaseApp.getApps(context).isEmpty()) return
        FirebaseMessaging.getInstance().subscribeToTopic(ReleaseTopic)
    }
}
