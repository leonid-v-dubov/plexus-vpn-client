package ing.plexus.vpn.subscription

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass

/** Cache-migration rule for additive lane CONNECT telemetry. A cached document
 * that carries relay inventory but no CONNECT value anywhere predates the server
 * marker (or at least cannot prove otherwise). Presence of the marker in the
 * cache is itself the completion proof: no separate durable success flag can
 * honestly distinguish a post-telemetry document from a refresh that happened
 * during a server/probe gap. */
object LaneTelemetryMigrationPolicy {
    fun refreshDue(endpoints: List<Endpoint>): Boolean =
        endpoints.any { it.routeClass == EndpointRouteClass.MskRelay } &&
            endpoints.none { it.laneConnectMs != null }
}
