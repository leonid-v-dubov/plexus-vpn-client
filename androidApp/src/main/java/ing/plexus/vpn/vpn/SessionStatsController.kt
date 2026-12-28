package ing.plexus.vpn.vpn

import android.os.Handler
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.core.control.SessionStatsCalculator
import ing.plexus.vpn.ui.SessionStatsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the live session-stats readout: the elapsed-time ticker, the xray
 *  outbound-metrics poll loop and the rendered uptime/throughput strings.
 *  The activity forwards lifecycle and tunnel events; all state visibility
 *  and cadence decisions live here so the polling is testable in isolation
 *  from the activity lifecycle. */
class SessionStatsController(
    private val scope: CoroutineScope,
    private val mainHandler: Handler,
    private val isTunnelActive: () -> Boolean,
    private val formatBytes: (Long) -> String,
    private val unavailableText: () -> String,
    private val tickIntervalMs: Long = DefaultTickIntervalMs,
) {

    var baseline by mutableStateOf<TunnelSessionStatsBaseline?>(null)
        private set

    var stats by mutableStateOf<SessionStatsUiState?>(null)
        private set

    private var proxyCounters by mutableStateOf<XrayOutboundMetrics.Counters?>(null)
    private var proxyCountersBaseline: TunnelSessionStatsBaseline? = null
    private var metricsPollJob: kotlinx.coroutines.Job? = null
    private var resumed = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            refresh()
            if (resumed && baseline != null) {
                mainHandler.postDelayed(this, tickIntervalMs)
            }
        }
    }

    fun onBaselineChanged(newBaseline: TunnelSessionStatsBaseline?) {
        baseline = newBaseline
        refresh()
        syncTicker()
    }

    fun onResume() {
        resumed = true
        refresh()
        syncTicker()
    }

    fun onPause() {
        resumed = false
        mainHandler.removeCallbacks(tickRunnable)
        metricsPollJob?.cancel()
        metricsPollJob = null
    }

    fun stop() {
        mainHandler.removeCallbacks(tickRunnable)
        metricsPollJob?.cancel()
        metricsPollJob = null
    }

    fun refresh() {
        val currentBaseline = baseline
        if (currentBaseline == null || !isTunnelActive()) {
            stats = null
            return
        }
        val counters = proxyCounters.takeIf { proxyCountersBaseline == currentBaseline }
        val totals = SessionStatsCalculator.totals(
            startedAtSeconds = currentBaseline.startedAtElapsedRealtimeSeconds,
            // The xray outbound counters start at zero with the engine whose
            // successful connect anchored this session.
            downloadBytesAtStart = 0L,
            uploadBytesAtStart = 0L,
            nowSeconds = SystemClock.elapsedRealtime() / 1000L,
            currentDownloadBytes = counters?.proxyDown,
            currentUploadBytes = counters?.proxyUp,
        )
        stats = SessionStatsUiState(
            uptimeText = formatDuration(totals.uptimeSeconds),
            downloadText = totals.downloadBytes?.let(formatBytes) ?: unavailableText(),
            uploadText = totals.uploadBytes?.let(formatBytes) ?: unavailableText(),
        )
    }

    private fun syncTicker() {
        mainHandler.removeCallbacks(tickRunnable)
        metricsPollJob?.cancel()
        metricsPollJob = null
        val currentBaseline = baseline
        if (resumed && currentBaseline != null) {
            mainHandler.postDelayed(tickRunnable, tickIntervalMs)
            val metricsPort = currentBaseline.metricsPort
            if (metricsPort != null) {
                metricsPollJob = scope.launch {
                    while (isActive) {
                        val counters = withContext(Dispatchers.IO) {
                            XrayOutboundMetrics.fetch(metricsPort)
                        }
                        if (!isActive || baseline != currentBaseline) break
                        if (counters != null) {
                            proxyCounters = counters
                            proxyCountersBaseline = currentBaseline
                            refresh()
                        }
                        delay(tickIntervalMs)
                    }
                }
            }
        }
    }

    private fun formatDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(java.util.Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
    }

    companion object {
        const val DefaultTickIntervalMs = 1_000L
    }
}
