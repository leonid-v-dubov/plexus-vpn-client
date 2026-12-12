package ing.plexus.vpn.reliability

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context

/** Platform JobScheduler is deliberately enough here: the watchdog performs only
 * local intent/state checks and the tunnel service owns any network work. No
 * WorkManager dependency, no periodic keepalive traffic and no exact-alarm drain. */
object VpnReliabilityScheduler {
    private const val WatchdogJobId = 731001
    private const val RestoreJobId = 731002
    private const val WatchdogIntervalMs = 15 * 60_000L
    private const val RestoreDeadlineSlackMs = 5 * 60_000L

    fun ensureWatchdog(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(WatchdogJobId) != null) return
        val component = ComponentName(context, VpnReliabilityJobService::class.java)
        val job = JobInfo.Builder(WatchdogJobId, component)
            .setPeriodic(WatchdogIntervalMs)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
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
