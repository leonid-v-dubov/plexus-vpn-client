package ing.plexus.vpn.diagnostics

import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.domain.Endpoint

/** Per-attempt wall time of each tunnel stage, measured inside the platform
 * stage methods. Keyed per endpoint so concurrent race preflights cannot
 * overwrite each other; null for stages an attempt never reached. */
data class AttemptStageDurations(
    var preflightMs: Long? = null,
    var startMs: Long? = null,
    var verifyMs: Long? = null,
)

/** One diagnostic event per connect attempt outcome carrying the stage
 * timings. Fields stay inside the documented diagnostics taxonomy: route
 * id/class, protocol, outcome class and millisecond timings only — never
 * endpoint ids, hosts, UUIDs or titles. */
object ConnectAttemptDiagnostics {
    const val EVENT = "connect.attempt"

    fun write(
        log: DiagnosticLog,
        endpoint: Endpoint,
        failureClass: ConnectFailureClass?,
        durations: AttemptStageDurations?,
    ) {
        log.basic(
            EVENT,
            "routeId" to endpoint.routeId,
            "routeClass" to endpoint.routeClass,
            "protocol" to endpoint.protocol,
            "outcome" to (failureClass ?: "success"),
            "preflightMs" to durations?.preflightMs,
            "startMs" to durations?.startMs,
            "verifyMs" to durations?.verifyMs,
        )
    }
}
