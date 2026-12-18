package ing.plexus.vpn.diagnostics

import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.domain.Endpoint

/** Local mirror of the availability-reporting connect-failure seam. Failed
 * attempts are the single most important forensic evidence in a "VPN does not
 * connect" investigation, and until now they only reached the opt-in server
 * pipeline — a device with reporting disabled exported a log in which every
 * connect looked successful simply because failures were never written.
 * Fields stay inside the documented diagnostics taxonomy: route id/class and
 * protocol only, never endpoint ids, hosts, UUIDs or titles. */
object ConnectFailureDiagnostics {
    const val EVENT = "connect.failure"

    fun write(
        log: DiagnosticLog,
        endpoint: Endpoint,
        failureClass: ConnectFailureClass,
        terminal: Boolean,
    ) {
        log.basic(
            EVENT,
            "routeId" to endpoint.routeId,
            "routeClass" to endpoint.routeClass,
            "protocol" to endpoint.protocol,
            "failureClass" to failureClass,
            "terminal" to terminal,
        )
    }
}
