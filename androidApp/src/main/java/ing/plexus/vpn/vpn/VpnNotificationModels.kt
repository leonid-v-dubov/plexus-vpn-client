package ing.plexus.vpn.vpn

import java.util.Locale
import kotlin.math.abs

data class VpnNotificationStats(
    val uptimeSeconds: Long,
    val downloadBytesPerSecond: Long?,
    val uploadBytesPerSecond: Long?,
    val downloadedBytes: Long?,
)

class VpnNotificationStatsTracker(
    private val startedAtElapsedMs: Long,
) {
    private var previousAtElapsedMs: Long? = null
    private var previousProxyDown: Long? = null
    private var previousProxyUp: Long? = null
    private var proxyDownOffset = 0L
    private var lastDownloadedBytes: Long? = null

    fun sample(
        counters: XrayOutboundMetrics.Counters?,
        nowElapsedMs: Long,
    ): VpnNotificationStats {
        var downloadRate: Long? = null
        var uploadRate: Long? = null
        if (counters != null) {
            val elapsedMs = previousAtElapsedMs?.let { nowElapsedMs - it }
            downloadRate = rate(previousProxyDown, counters.proxyDown, elapsedMs)
            uploadRate = rate(previousProxyUp, counters.proxyUp, elapsedMs)
            previousProxyDown?.let { previous ->
                if (counters.proxyDown < previous) proxyDownOffset += previous
            }
            previousProxyDown = counters.proxyDown
            previousProxyUp = counters.proxyUp
            previousAtElapsedMs = nowElapsedMs
            lastDownloadedBytes = proxyDownOffset + counters.proxyDown
        }
        return VpnNotificationStats(
            uptimeSeconds = uptimeSeconds(nowElapsedMs),
            downloadBytesPerSecond = downloadRate,
            uploadBytesPerSecond = uploadRate,
            downloadedBytes = lastDownloadedBytes,
        )
    }

    fun uptimeSeconds(nowElapsedMs: Long): Long =
        ((nowElapsedMs - startedAtElapsedMs) / 1000L).coerceAtLeast(0L)

    private fun rate(previous: Long?, current: Long, elapsedMs: Long?): Long? {
        if (previous == null || elapsedMs == null || elapsedMs <= 0L || current < previous) return null
        return ((current - previous).toDouble() * 1000.0 / elapsedMs.toDouble()).toLong()
    }
}

object VpnNotificationFormat {
    fun duration(totalSeconds: Long): String {
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun bytes(bytes: Long, locale: Locale): String {
        val abs = abs(bytes.toDouble())
        return when {
            abs >= 1_000_000_000.0 -> String.format(locale, "%.1f GB", bytes / 1_000_000_000.0)
            abs >= 1_000_000.0 -> String.format(locale, "%.1f MB", bytes / 1_000_000.0)
            abs >= 1_000.0 -> String.format(locale, "%.1f KB", bytes / 1_000.0)
            else -> "$bytes B"
        }
    }

    fun bytesPerSecond(bytesPerSecond: Long, locale: Locale): String =
        bytes(bytesPerSecond, locale) + "/s"

    fun flagEmoji(isoCountryCode: String): String? {
        if (isoCountryCode.length != 2 || !isoCountryCode.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        val out = StringBuilder()
        isoCountryCode.uppercase(Locale.ROOT).forEach { ch ->
            out.appendCodePoint(0x1F1E6 + ch.code - 'A'.code)
        }
        return out.toString()
    }
}

object VpnNotificationCountryLookup {
    private val lookupLocales = listOf(Locale.ENGLISH, Locale.GERMAN, Locale.forLanguageTag("ru"))
    private val lookupCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val aliases = listOf(
        "helsinki" to "fi",
        "хельсинки" to "fi",
        "finland" to "fi",
        "finnland" to "fi",
        "финляндия" to "fi",
        "moscow" to "ru",
        "moskau" to "ru",
        "москва" to "ru",
        "russia" to "ru",
        "russland" to "ru",
        "россия" to "ru",
        "frankfurt" to "de",
        "франкфурт" to "de",
        "nuremberg" to "de",
        "nürnberg" to "de",
        "нюрнберг" to "de",
    )
    private val localizedNames: List<Pair<String, String>> by lazy {
        val names = mutableListOf<Pair<String, String>>()
        Locale.getISOCountries().forEach { iso ->
            lookupLocales.forEach { locale ->
                val displayName = normalize(regionLocale(iso).getDisplayCountry(locale))
                if (displayName.isNotEmpty()) names += displayName to iso.lowercase(Locale.ROOT)
            }
        }
        names.sortByDescending { it.first.length }
        names
    }

    fun isoCountryCode(title: String?): String? {
        val normalizedTitle = normalize(title ?: return null)
        if (normalizedTitle.isEmpty()) return null
        lookupCache[normalizedTitle]?.let { cached ->
            return cached.takeIf { it.isNotEmpty() }
        }
        var resolved: String? = null
        aliases.forEach { (alias, iso) ->
            if (resolved == null && containsPhrase(normalizedTitle, alias)) resolved = iso
        }
        if (resolved == null) {
            localizedNames.forEach { (name, iso) ->
                if (resolved == null && containsPhrase(normalizedTitle, name)) resolved = iso
            }
        }
        lookupCache[normalizedTitle] = resolved.orEmpty()
        return resolved
    }

    fun displayCountry(isoCountryCode: String, locale: Locale): String =
        regionLocale(isoCountryCode).getDisplayCountry(locale)

    private fun regionLocale(isoCountryCode: String): Locale =
        Locale.Builder().setRegion(isoCountryCode.uppercase(Locale.ROOT)).build()

    private fun normalize(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private fun containsPhrase(text: String, phrase: String): Boolean =
        text == phrase || text.startsWith("$phrase ") || text.endsWith(" $phrase") || text.contains(" $phrase ")
}
