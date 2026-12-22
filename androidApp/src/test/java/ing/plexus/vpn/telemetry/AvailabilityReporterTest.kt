package ing.plexus.vpn.telemetry

import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.net.AndroidNetworkIdentityProvider
import ing.plexus.vpn.settings.VpnSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AvailabilityReporterTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val endpoint = Endpoint(
        id = "route",
        title = "Finland",
        protocol = TransportProtocol.VlessReality,
        routeClass = EndpointRouteClass.Direct,
    )

    private fun newReporter(context: FakeAndroidContext): AvailabilityReporter {
        val settings = VpnSettingsStore(context)
        settings.setAvailabilityReportingEnabled(true)
        return AvailabilityReporter(
            context,
            settings,
            AndroidNetworkIdentityProvider(context),
        )
    }

    @Test
    fun `local routing absence never reaches the report queue`() {
        val reporter = newReporter(FakeAndroidContext(temporaryFolder.newFolder()))

        reporter.recordConnect(
            endpoint,
            success = false,
            failureClass = ConnectFailureClass.NetworkUnreachable,
            latencyMs = null,
        )

        // ENETUNREACH is always a local-path property — it must not paint a
        // red cell in the route availability matrix.
        assertEquals(0, reporter.pendingCount())
    }

    @Test
    fun `genuine connect failure still records`() {
        val reporter = newReporter(FakeAndroidContext(temporaryFolder.newFolder()))

        reporter.recordConnect(
            endpoint,
            success = false,
            failureClass = ConnectFailureClass.ConnectTimeout,
            latencyMs = null,
        )

        assertEquals(1, reporter.pendingCount())
    }

    @Test
    fun `successful connect still records`() {
        val reporter = newReporter(FakeAndroidContext(temporaryFolder.newFolder()))

        reporter.recordConnect(endpoint, success = true, failureClass = null, latencyMs = 120)

        assertEquals(1, reporter.pendingCount())
    }
}
