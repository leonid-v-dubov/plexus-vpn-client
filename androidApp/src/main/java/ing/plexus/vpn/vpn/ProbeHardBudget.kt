package ing.plexus.vpn.vpn

import java.util.concurrent.atomic.AtomicReference

/** Runs a read-only probe on a sacrificial daemon worker and joins it for
 *  [timeoutMs] + [graceMs]. Platform DNS resolution inside blocking network
 *  calls can outlive every socket timeout on a silently filtered network, so
 *  an overrun reports [onAbandoned], runs the [onTimeout] cleanup and answers
 *  [fallback] while the worker is interrupted and left to finish on its own.
 *  Abandoning a probe worker is safe only because the work is read-only,
 *  unlike engine start/stop. */
internal object ProbeHardBudget {

    fun <T> run(
        timeoutMs: Long,
        graceMs: Long,
        threadName: String,
        fallback: T,
        onAbandoned: () -> Unit = {},
        onTimeout: () -> Unit = {},
        block: () -> T,
    ): T {
        val outcome = AtomicReference<T>()
        val worker = Thread(
            {
                runCatching { outcome.set(block()) }
            },
            threadName,
        )
        worker.isDaemon = true
        worker.start()
        try {
            worker.join(timeoutMs + graceMs)
        } catch (_: InterruptedException) {
            runCatching { onTimeout() }
            worker.interrupt()
            return fallback
        }
        if (worker.isAlive) {
            onAbandoned()
            runCatching { onTimeout() }
            worker.interrupt()
            return fallback
        }
        return outcome.get() ?: fallback
    }
}
