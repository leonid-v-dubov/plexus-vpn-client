package ing.plexus.vpn.update

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import ing.plexus.vpn.BuildConfig

/** Compile-time seam to the full-flavor-only download service. The play flavor
 * physically lacks that component, so callers address it by component name. */
object AppUpdateDownloadServiceLauncher {
    const val ActionStart = "ing.plexus.vpn.action.START_UPDATE_DOWNLOAD"
    const val ActionCancel = "ing.plexus.vpn.action.CANCEL_UPDATE_DOWNLOAD"
    const val ExtraDownloadToken = "download_token"
    private const val ServiceClassName = "ing.plexus.vpn.update.AppUpdateDownloadService"

    fun start(context: Context, downloadToken: String? = null): Boolean {
        if (BuildConfig.FLAVOR != "full") return false
        return runCatching {
            ContextCompat.startForegroundService(
                context,
                intent(context, ActionStart).putExtra(ExtraDownloadToken, downloadToken),
            )
        }.isSuccess
    }

    fun cancel(context: Context, downloadToken: String? = null): Boolean {
        if (BuildConfig.FLAVOR != "full") return false
        return runCatching {
            context.startService(
                intent(context, ActionCancel).putExtra(ExtraDownloadToken, downloadToken),
            ) != null
        }.getOrDefault(false)
    }

    private fun intent(context: Context, action: String): Intent =
        Intent().setClassName(context, ServiceClassName).setAction(action)
}
