package ing.plexus.vpn.diagnostics

import ing.plexus.vpn.core.domain.Endpoint

object ConnectSuccessDiagnostics {
    const val EVENT = "connect.success"

    fun write(log: DiagnosticLog, endpoint: Endpoint, latencyMs: Long?) {
        log.basic(
            EVENT,
            "routeId" to endpoint.routeId,
            "routeClass" to endpoint.routeClass,
            "protocol" to endpoint.protocol,
            "latencyMs" to latencyMs,
        )
    }
}
