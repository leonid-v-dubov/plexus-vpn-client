package ing.plexus.vpn.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import ing.plexus.vpn.BuildConfig
import ing.plexus.vpn.ReleasePushSubscription
import ing.plexus.vpn.update.AppUpdateNotifier

/** Release pushes are data-only wake-up hints. The payload never carries an artifact URL or
 * install instructions; it only causes the existing local update notification to open the app,
 * where the full flavor performs its normal signed-manifest/hash-checked update flow. */
class ReleasePushService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        if (BuildConfig.FLAVOR != "full") return
        val data = message.data
        if (data["type"] != "vpn_update") return
        val version = data["version"].orEmpty()
        val versionCode = data["versionCode"]?.toIntOrNull() ?: return
        AppUpdateNotifier(applicationContext).notifyReleasePushHint(
            version = version,
            versionCode = versionCode,
            currentVersionCode = BuildConfig.VERSION_CODE,
        )
    }

    override fun onNewToken(token: String) {
        ReleasePushSubscription.subscribe(applicationContext)
    }
}
