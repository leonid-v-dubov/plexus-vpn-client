package ing.plexus.vpn.subscription

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneTelemetryMigrationPolicyTest {
    @Test
    fun `relay inventory without connect telemetry migrates once`() {
        assertTrue(LaneTelemetryMigrationPolicy.refreshDue(
            migrationDone = false,
            endpoints = listOf(endpoint(EndpointRouteClass.MskRelay)),
        ))
    }

    @Test
    fun `completed migration does not weaken the twenty four hour cache floor`() {
        assertFalse(LaneTelemetryMigrationPolicy.refreshDue(
            migrationDone = true,
            endpoints = listOf(endpoint(EndpointRouteClass.MskRelay)),
        ))
    }

    @Test
    fun `any connect marker proves the cached document is post migration`() {
        assertFalse(LaneTelemetryMigrationPolicy.refreshDue(
            migrationDone = false,
            endpoints = listOf(endpoint(EndpointRouteClass.MskRelay, laneConnectMs = 31)),
        ))
    }

    @Test
    fun `relay free inventory does not spend a migration refresh`() {
        assertFalse(LaneTelemetryMigrationPolicy.refreshDue(
            migrationDone = false,
            endpoints = listOf(endpoint(EndpointRouteClass.Direct)),
        ))
    }

    private fun endpoint(routeClass: EndpointRouteClass, laneConnectMs: Int? = null) = Endpoint(
        id = routeClass.name,
        title = "Exit",
        protocol = TransportProtocol.VlessReality,
        routeClass = routeClass,
        laneConnectMs = laneConnectMs,
    )
}
