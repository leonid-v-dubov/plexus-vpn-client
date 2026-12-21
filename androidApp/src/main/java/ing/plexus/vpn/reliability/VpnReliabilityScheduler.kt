package ing.plexus.vpn.reliability

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context

/** Platform JobScheduler is deliberately enough here: the watchdog performs only
 * local intent/state checks and the tunnel service owns any network work. No
 * WorkManager dependency, no periodic keepalive traffic and no exact-alarm drain.
 * The full alternatives review — including why none of the stronger scheduler
 * APIs can beat OEM idle for a dead process, and why always-on enrollment is
 * the real fix — lives in docs/vpn-restoration-scheduler-review.md.
 *
 * Two shape decisions verified in that review:
 *  - explicit minimum flex: the one-argument setPeriodic() silently uses flex =
 *    interval, which allows a worst-case 30-minute gap even without any idle
 *    deferral; the 5-minute platform minimum flex bounds it to 20 minutes.
 *  - no network constraint on the watchdog: the evaluation is purely local, and
 *    a constraint the work does not need only gives the scheduler another
 *    reason to defer. The restore job keeps it — starting the tunnel with no
 *    network at all is pointless work. */
object VpnReliabilityScheduler {
    private const val WatchdogJobId = 731001
    private const val RestoreJobId = 731002
    private const val WatchdogIntervalMs = 15 * 60_000L
    private const val WatchdogFlexMs = 5 * 60_000L
    private const val RestoreDeadlineSlackMs = 5 * 60_000L

    fun ensureWatchdog(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val pending = scheduler.getPendingJob(WatchdogJobId)
        if (pending != null && pending.intervalMillis == WatchdogIntervalMs &&
            pending.flexMillis == WatchdogFlexMs
        ) {
            return
        }
        // Persisted jobs survive app updates, so the tightened shape from an
        // older install would otherwise never apply: cancel and re-register.
        scheduler.cancel(WatchdogJobId)
        val component = ComponentName(context, VpnReliabilityJobService::class.java)
        val job = JobInfo.Builder(WatchdogJobId, component)
            .setPeriodic(WatchdogIntervalMs, WatchdogFlexMs)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
    }

    fun scheduleRestore(context: Context, delayMs: Long) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        scheduler.cancel(RestoreJobId)
        val component = ComponentName(context, VpnReliabilityJobService::class.java)
        val latency = delayMs.coerceAtLeast(0L)
        val job = JobInfo.Builder(RestoreJobId, component)
            .setMinimumLatency(latency)
            .setOverrideDeadline(latency + RestoreDeadlineSlackMs)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
    }

    fun cancelRestore(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(RestoreJobId)
    }

    fun cancelWatchdog(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(WatchdogJobId)
    }
}
