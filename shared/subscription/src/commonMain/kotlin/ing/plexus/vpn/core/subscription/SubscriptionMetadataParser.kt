package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.domain.QuotaSnapshot
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Parses the metadata headers served with legacy subscriptions. Header keys
 * are expected to be lowercase; absent or malformed values simply stay absent. */
object SubscriptionMetadataParser {
    fun quota(headers: Map<String, String>): QuotaSnapshot {
        val fields = userinfoFields(headers["subscription-userinfo"]) ?: return QuotaSnapshot()
        val upload = fields["upload"] ?: 0L
        val download = fields["download"] ?: 0L
        val dailyFields = userinfoFields(headers["subscription-userinfo-daily"])
        val dailyUsed = dailyFields?.let { (it["upload"] ?: 0L) + (it["download"] ?: 0L) }
        return QuotaSnapshot(
            usedBytes = upload + download,
            totalBytes = fields["total"],
            expiresAtEpochSeconds = fields["expire"],
            dailyUsedBytes = dailyUsed,
            dailyTotalBytes = dailyFields?.get("total"),
            dailyResetAtEpochSeconds = dailyFields?.get("reset"),
        )
    }

    private fun userinfoFields(header: String?): Map<String, Long>? {
        if (header == null) return null
        return header.split(';')
            .mapNotNull {
                val key = it.substringBefore('=').trim().lowercase()
                val value = it.substringAfter('=', "").trim().toLongOrNull()
                if (key.isBlank() || value == null) null else key to value
            }
            .toMap()
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun profileTitle(headers: Map<String, String>): String? {
        val raw = headers["profile-title"]?.trim() ?: return null
        if (!raw.startsWith("base64:")) return raw.ifBlank { null }
        return runCatching {
            Base64.decode(raw.removePrefix("base64:")).decodeToString()
        }.getOrNull()?.ifBlank { null }
    }

    fun updateIntervalHours(headers: Map<String, String>): Int? =
        headers["profile-update-interval"]?.trim()?.toIntOrNull()?.takeIf { it > 0 }
}
