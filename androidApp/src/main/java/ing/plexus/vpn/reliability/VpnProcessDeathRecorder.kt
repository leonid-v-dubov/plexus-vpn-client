package ing.plexus.vpn.reliability

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.settings.VpnSettingsStore
import org.json.JSONObject
import java.io.File

/** Local forensic journal for unexpected process deaths. It intentionally stores
 * only platform-provided process metadata; endpoint ids, hosts, subscription data,
 * network names and credentials are never part of this journal. */
object VpnProcessDeathRecorder {
    private const val PrefsName = "vpn_process_death_recorder"
    private const val KeyLatestTimestamp = "latest_timestamp"
    // Internal rather than private so the diagnostics export can embed the
    // journal without duplicating the name; the writer stays the sole owner.
    internal const val JournalFileName = "vpn-process-deaths.jsonl"
    private const val MaxJournalLines = 50
    private const val MaxDescriptionChars = 160

    fun recordNewDeaths(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val activityManager = context.getSystemService(ActivityManager::class.java) ?: return
        val exits = runCatching {
            activityManager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
        }.getOrNull().orEmpty()
        if (exits.isEmpty()) return
        val preferences = context.applicationContext.getSharedPreferences(PrefsName, Context.MODE_PRIVATE)
        val previousLatest = preferences.getLong(KeyLatestTimestamp, 0L)
        val fresh = exits
            .filter { it.timestamp > previousLatest }
            .sortedBy { it.timestamp }
        if (fresh.isEmpty()) return
        fresh.forEach { info -> append(context, info) }
        preferences.edit()
            .putLong(KeyLatestTimestamp, fresh.maxOf { it.timestamp })
            .commit()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun hiddenSubReason(info: ApplicationExitInfo): Int? = runCatching {
        ApplicationExitInfo::class.java.getMethod("getSubReason").invoke(info) as? Int
    }.getOrNull()

    @RequiresApi(Build.VERSION_CODES.R)
    private fun append(context: Context, info: ApplicationExitInfo) {
        val desiredConnected = VpnSettingsStore(context).vpnDesiredConnected()
        val description = info.description
            ?.replace(Regex("\\s+"), " ")
            ?.take(MaxDescriptionChars)
        // The platform records a subreason in dumpsys, but the getter is not
        // part of the public SDK surface. Reflection is strictly best-effort:
        // the forensic record remains useful on builds where hidden-api access
        // is denied.
        val subReason = hiddenSubReason(info)
        val rowObject = JSONObject()
            .put("timestampEpochMs", info.timestamp)
            .put("pid", info.pid)
            .put("reason", info.reason)
            .put("status", info.status)
            .put("importance", info.importance)
            .put("pssKb", info.pss)
            .put("rssKb", info.rss)
            .put("description", description)
            .put("desiredConnectedAtCapture", desiredConnected)
        subReason?.let { rowObject.put("subreason", it) }
        val row = rowObject.toString()
        runCatching {
            val file = File(context.filesDir, JournalFileName)
            val existing = if (file.isFile) file.readLines().takeLast(MaxJournalLines - 1) else emptyList()
            file.writeText((existing + row).joinToString("\n", postfix = "\n"))
        }
        DiagnosticLog(context).basic(
            "reliability.processdeath",
            "reason" to info.reason,
            "subreason" to subReason,
            "importance" to info.importance,
            "desired" to desiredConnected,
            // Exemption state at detection time, not at death time — still the
            // best available evidence when judging OEM kill candidates.
            "batteryExempt" to runCatching {
                context.getSystemService(android.os.PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(context.packageName)
            }.getOrNull(),
        )
        VpnRestorationTracker.noteProcessDeath(context, info.timestamp, info.reason)
    }
}
