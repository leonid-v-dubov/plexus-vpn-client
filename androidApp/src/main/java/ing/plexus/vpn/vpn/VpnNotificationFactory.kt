package ing.plexus.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.widget.RemoteViews
import ing.plexus.vpn.MainActivity
import ing.plexus.vpn.R
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.settings.VpnSettingsStore
import java.util.Locale

class VpnNotificationFactory(
    private val context: Context,
) {
    @Volatile private var channelEnsured = false

    fun build(
        channelId: String,
        blackholeActive: Boolean,
        snapshot: ConnectionSnapshot,
        stats: VpnNotificationStats?,
    ): Notification {
        ensureChannel(channelId)
        val localized = localizedContext()
        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setColor(0xFF3B82F6.toInt())

        if (blackholeActive) {
            val title = localized.getString(R.string.notification_blackhole_title)
            val text = localized.getString(R.string.notification_blackhole_text)
            return builder
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .build()
        }

        val locale = localized.resources.configuration.locales[0] ?: Locale.getDefault()
        val endpointTitle = snapshot.endpointTitle?.takeIf { it.isNotBlank() }
        val isoCountry = VpnNotificationCountryLookup.isoCountryCode(endpointTitle)
        val location = when {
            isoCountry != null -> VpnNotificationCountryLookup.displayCountry(isoCountry, locale)
            endpointTitle != null -> endpointTitle
            else -> localized.getString(R.string.app_name)
        }
        val status = statusText(localized, snapshot.phase)
        val unknown = localized.getString(R.string.latency_unknown)
        val uptimeText = stats?.uptimeSeconds?.let(VpnNotificationFormat::duration) ?: unknown
        val downloadSpeedText = stats?.downloadBytesPerSecond
            ?.let { VpnNotificationFormat.bytesPerSecond(it, locale) }
            ?: unknown
        val uploadSpeedText = stats?.uploadBytesPerSecond
            ?.let { VpnNotificationFormat.bytesPerSecond(it, locale) }
            ?: unknown
        val downloadedText = stats?.downloadedBytes
            ?.let { VpnNotificationFormat.bytes(it, locale) }
            ?: unknown
        val locationStatus = "$location · $status"
        val speedSummary = "↓ $downloadSpeedText · ↑ $uploadSpeedText · Σ $downloadedText"

        val collapsed = RemoteViews(context.packageName, R.layout.notification_vpn_status_collapsed)
        collapsed.setTextViewText(R.id.notification_location, locationStatus)
        collapsed.setTextViewText(R.id.notification_duration, uptimeText)
        collapsed.setTextViewText(R.id.notification_speed_summary, speedSummary)
        applyFlag(collapsed, isoCountry, localized.getString(R.string.notification_country_flag))

        val expanded = RemoteViews(context.packageName, R.layout.notification_vpn_status_expanded)
        expanded.setTextViewText(R.id.notification_location, location)
        expanded.setTextViewText(R.id.notification_status, status)
        expanded.setTextViewText(R.id.notification_duration, uptimeText)
        expanded.setTextViewText(R.id.notification_download_speed_label, localized.getString(R.string.notification_download_speed_label))
        expanded.setTextViewText(R.id.notification_upload_speed_label, localized.getString(R.string.notification_upload_speed_label))
        expanded.setTextViewText(R.id.notification_download_speed, downloadSpeedText)
        expanded.setTextViewText(R.id.notification_upload_speed, uploadSpeedText)
        expanded.setTextViewText(R.id.notification_downloaded_label, localized.getString(R.string.notification_downloaded_session_label))
        expanded.setTextViewText(R.id.notification_downloaded, downloadedText)
        applyFlag(expanded, isoCountry, localized.getString(R.string.notification_country_flag))

        return builder
            .setContentTitle(locationStatus)
            .setContentText(speedSummary)
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .build()
    }

    private fun applyFlag(views: RemoteViews, isoCountry: String?, contentDescription: String) {
        val vectorResource = when (isoCountry) {
            "fi" -> R.drawable.ic_flag_finland
            "ru" -> R.drawable.ic_flag_russia
            else -> null
        }
        if (vectorResource != null) {
            views.setImageViewResource(R.id.notification_flag_image, vectorResource)
            views.setViewVisibility(R.id.notification_flag_image, View.VISIBLE)
            views.setViewVisibility(R.id.notification_flag_emoji, View.GONE)
            views.setContentDescription(R.id.notification_flag_image, contentDescription)
        } else {
            val emoji = isoCountry?.let(VpnNotificationFormat::flagEmoji)
            if (emoji != null) {
                views.setTextViewText(R.id.notification_flag_emoji, emoji)
                views.setViewVisibility(R.id.notification_flag_emoji, View.VISIBLE)
                views.setContentDescription(R.id.notification_flag_emoji, contentDescription)
            } else {
                views.setViewVisibility(R.id.notification_flag_emoji, View.GONE)
            }
            views.setViewVisibility(R.id.notification_flag_image, View.GONE)
        }
    }

    private fun statusText(context: Context, phase: ConnectionPhase): String = context.getString(
        when (phase) {
            ConnectionPhase.Selecting,
            ConnectionPhase.Connecting,
            -> R.string.connecting
            ConnectionPhase.Connected -> R.string.connected
            ConnectionPhase.Degraded -> R.string.degraded
            ConnectionPhase.Reconnecting -> R.string.reconnecting
            ConnectionPhase.Error -> R.string.connection_failed
            ConnectionPhase.Idle,
            ConnectionPhase.Stopped,
            -> R.string.disconnected
        },
    )

    private fun ensureChannel(channelId: String) {
        if (channelEnsured) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                channelId,
                localizedContext().getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        channelEnsured = true
    }

    private fun localizedContext(): Context {
        val languageTag = VpnSettingsStore.languageTag(context) ?: return context
        val locale = Locale.forLanguageTag(languageTag)
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return context.createConfigurationContext(configuration)
    }
}
