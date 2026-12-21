package ing.plexus.vpn.reliability

import android.app.ApplicationExitInfo
import android.content.Context
import android.os.PowerManager
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.settings.VpnSettingsStore

/** Measures how long desired-connected connectivity stayed unrestored after the
 * app process died. The episode clock starts at the platform-reported death
 * timestamp — not at detection time — because the dead process cannot observe
 * anything itself, and closes when a verified tunnel is reported through
 * [noteTunnelConnected]. Episodes persist in synchronous preferences because the
 * process they describe is exactly the one that may die before completion.
 *
 * Only process-death loss is measured here: network-level reconnects happen
 * inside a live service whose own diagnostics already carry their timing, while
 * a dead process leaves no other evidence. User-caused stops are excluded — after
 * a force-stop nothing is supposed to restore the tunnel, so there is no
 * restoration latency to measure. */
object VpnRestorationTracker {
    private const val PrefsName = "vpn_restoration"
    private const val KeyEpisodeOpenedAt = "episode_opened_at"
    private const val KeyEpisodeEvidence = "episode_evidence"
    private const val KeyEpisodeCount = "episode_count"
    private const val KeyLongestMs = "longest_ms"
    private const val BucketCountPrefix = "bucket_count_"

    internal const val EvidenceProcessDeath = "processdeath"

    internal data class Snapshot(
        val episodeCount: Int,
        val longestMs: Long,
        val bucketCounts: Map<String, Int>,
        val openEpisodeOpenedAt: Long,
    )

    /** The closed episode returned to callers so user-visible recovery
     *  transparency can key off the same measurement without re-reading prefs. */
    data class ClosedEpisode(
        val durationMs: Long,
        val evidence: String,
    )

    /** Opens a restoration episode for a freshly journaled process death. The
     * first open wins: later deaths belong to processes that were already trying
     * to restore, while the user's unprotected window started with the first one. */
    fun noteProcessDeath(context: Context, deathTimestampEpochMs: Long, reason: Int) {
        if (reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
            reason == ApplicationExitInfo.REASON_USER_STOPPED
        ) {
            return
        }
        openEpisodeIfEligible(context, deathTimestampEpochMs, EvidenceProcessDeath)
    }

    fun noteTunnelConnected(context: Context, restoredAtEpochMs: Long = System.currentTimeMillis()): ClosedEpisode? {
        val preferences = preferences(context)
        val openedAt = preferences.getLong(KeyEpisodeOpenedAt, 0L)
        if (openedAt <= 0L) return null
        val evidence = preferences.getString(KeyEpisodeEvidence, EvidenceProcessDeath) ?: EvidenceProcessDeath
        // Wall-clock skew can make the interval negative; the outage was real,
        // so clamp instead of dropping the only measurement the incident has.
        val durationMs = (restoredAtEpochMs - openedAt).coerceAtLeast(0L)
        val bucket = RestorationBuckets.bucketFor(durationMs)
        val episodeCount = preferences.getInt(KeyEpisodeCount, 0) + 1
        val longest = maxOf(preferences.getLong(KeyLongestMs, 0L), durationMs)
        preferences.edit()
            .remove(KeyEpisodeOpenedAt)
            .remove(KeyEpisodeEvidence)
            .putInt(KeyEpisodeCount, episodeCount)
            .putLong(KeyLongestMs, longest)
            .putInt(BucketCountPrefix + bucket, preferences.getInt(BucketCountPrefix + bucket, 0) + 1)
            .commit()
        val powerManager = runCatching {
            context.getSystemService(PowerManager::class.java)
        }.getOrNull()
        DiagnosticLog(context).basic(
            "reliability.restoration.completed",
            "durationMs" to durationMs,
            "bucket" to bucket,
            "evidence" to evidence,
            // Close-time device state, not death-time — still the only observable
            // sample, and idle-at-close is exactly what a doze-deferred restore shows.
            "deviceIdle" to runCatching { powerManager?.isDeviceIdleMode }.getOrNull(),
            "batteryExempt" to runCatching {
                powerManager?.isIgnoringBatteryOptimizations(context.packageName)
            }.getOrNull(),
        )
        return ClosedEpisode(durationMs = durationMs, evidence = evidence)
    }

    /** User intent changed in a way that makes any open episode meaningless:
     * explicit disconnect and revoke mean the tunnel should stay down, pause means
     * the user deliberately scheduled the interruption. No completion is recorded. */
    fun discardEpisode(context: Context) {
        preferences(context).edit()
            .remove(KeyEpisodeOpenedAt)
            .remove(KeyEpisodeEvidence)
            .commit()
    }

    internal fun snapshot(context: Context): Snapshot {
        val preferences = preferences(context)
        return Snapshot(
            episodeCount = preferences.getInt(KeyEpisodeCount, 0),
            longestMs = preferences.getLong(KeyLongestMs, 0L),
            bucketCounts = RestorationBuckets.ids.associateWith { preferences.getInt(BucketCountPrefix + it, 0) },
            openEpisodeOpenedAt = preferences.getLong(KeyEpisodeOpenedAt, 0L),
        )
    }

    private fun openEpisodeIfEligible(context: Context, openedAtEpochMs: Long, evidence: String) {
        val settingsStore = VpnSettingsStore(context)
        if (!settingsStore.vpnDesiredConnected()) return
        if (!settingsStore.vpnSessionWasConnected()) return
        if (settingsStore.vpnPauseUntil() > System.currentTimeMillis()) return
        val preferences = preferences(context)
        if (preferences.getLong(KeyEpisodeOpenedAt, 0L) > 0L) return
        preferences.edit()
            .putLong(KeyEpisodeOpenedAt, openedAtEpochMs)
            .putString(KeyEpisodeEvidence, evidence)
            .commit()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PrefsName, Context.MODE_PRIVATE)
}

/** Coarse latency buckets. Exact millisecond values stay in the local diagnostic
 * ring; the persistent histogram only accumulates bucket counts so long-term
 * evidence survives ring rotation without storing per-incident timelines. */
internal object RestorationBuckets {
    private const val MinuteMs = 60_000L
    val ids = listOf("lt1m", "1to5m", "5to15m", "15to30m", "gte30m")

    fun bucketFor(durationMs: Long): String = when {
        durationMs < MinuteMs -> ids[0]
        durationMs < 5 * MinuteMs -> ids[1]
        durationMs < 15 * MinuteMs -> ids[2]
        durationMs < 30 * MinuteMs -> ids[3]
        else -> ids[4]
    }
}
