package ing.plexus.vpn.reliability

import android.app.job.JobParameters
import android.app.job.JobService

class VpnReliabilityJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val source = when (params?.jobId) {
            731001 -> "watchdog"
            731002 -> "restore"
            else -> "job"
        }
        Thread({
            VpnProcessDeathRecorder.recordNewDeaths(applicationContext)
            VpnReliabilityController.evaluate(applicationContext, source)
            jobFinished(params, false)
        }, "vpn-reliability-job").start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
