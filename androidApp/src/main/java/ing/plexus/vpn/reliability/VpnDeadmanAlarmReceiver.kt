package ing.plexus.vpn.reliability

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Delivery endpoint for the chained exact-and-allow-while-idle alarm. The
 * alarm is armed by AlarmManager, so it still fires after the process died —
 * which is exactly the case the JobScheduler watchdog cannot cover inside
 * deep OEM idle. Evaluation itself re-arms the next tick through the shared
 * scheduler sync, keeping the chain self-sustaining while intent says a
 * tunnel should exist. */
class VpnDeadmanAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ActionDeadman) return
        val pendingResult = goAsync()
        Thread({
            try {
                VpnProcessDeathRecorder.recordNewDeaths(context)
                VpnReliabilityController.evaluate(context, SourceDeadmanAlarm)
            } finally {
                pendingResult.finish()
            }
        }, "vpn-deadman-alarm").start()
    }

    companion object {
        const val ActionDeadman = "ing.plexus.vpn.action.DEADMAN_ALARM"
        const val SourceDeadmanAlarm = "deadman-alarm"
    }
}
