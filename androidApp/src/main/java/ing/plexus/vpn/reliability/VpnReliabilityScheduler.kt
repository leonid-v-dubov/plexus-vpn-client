package ing.plexus.vpn.reliability

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build

/** Platform JobScheduler is deliberately enough here: the watchdog performs only
 * local intent/state checks and the tunnel service owns any network work. No
 * WorkManager dependency, no periodic keepalive traffic.
 *
 * One narrow exception exists on top of the job floor: a single chained
 * exact-and-allow-while-idle alarm (the "deadman"). Field forensics on
 * aggressive OEM builds (docs/vpn-restoration-scheduler-review.md addendum)
 * showed JobScheduler starving for 93 minutes inside deep idle even with
 * always-on VPN enrolled and battery exemption granted. An exact alarm is the
 * only app-schedulable delivery path that fires inside doze, and it survives
 * process death because AlarmManager owns it. It is deliberately NOT a
 * repeating drain: one alarm per ~15 minutes, armed only while durable
 * intent says a tunnel should exist, cancelled on explicit disconnect, and
 * silently absent when the platform denies exact alarms (no new permission is
 * requested — battery-optimization exemption already satisfies
 * canScheduleExactAlarms on Android 14+).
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
    private const val DeadmanRequestCode = 731011
    private const val DeadmanIntervalMs = 15 * 60_000L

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

    /** Arms (or re-arms) the single pending deadman alarm. Re-arming on every
     * evaluation keeps the chain alive at a fixed cadence; the pending intent
     * is FLAG_UPDATE_CURRENT so the trigger simply moves forward. */
    @SuppressLint("MissingPermission")
    fun ensureDeadman(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        if (!canScheduleExactAlarms(alarmManager)) return
        runCatching {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + DeadmanIntervalMs,
                deadmanPendingIntent(context),
            )
        }
    }

    fun cancelDeadman(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { alarmManager.cancel(deadmanPendingIntent(context)) }
    }

    fun cancelRestore(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(RestoreJobId)
    }

    fun cancelWatchdog(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(WatchdogJobId)
    }

    private fun deadmanPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, VpnDeadmanAlarmReceiver::class.java)
            .setAction(VpnDeadmanAlarmReceiver.ActionDeadman)
        return PendingIntent.getBroadcast(
            context,
            DeadmanRequestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun canScheduleExactAlarms(alarmManager: AlarmManager): Boolean {
        // Pre-S exact alarms needed no permission; on S+ canScheduleExactAlarms
        // already folds in the power-save exemption this app asks for, so the
        // feature activates without any additional consent surface.
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()
    }
}
