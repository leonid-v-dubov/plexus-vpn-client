package ing.plexus.vpn.subscription

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass

/** One-shot cache-migration rule for additive lane CONNECT telemetry. A
 * cached document that carries relay inventory but no CONNECT value anywhere
 * predates the server marker (or at least cannot prove otherwise), so the
 * client may spend one foreground refresh inside the ordinary automatic
 * attempt throttle instead of waiting out the deliberate 24h cache floor. */
object LaneTelemetryMigrationPolicy {
    fun refreshDue(migrationDone: Boolean, endpoints: List<Endpoint>): Boolean =
        !migrationDone &&
            endpoints.any { it.routeClass == EndpointRouteClass.MskRelay } &&
            endpoints.none { it.laneConnectMs != null }
}
