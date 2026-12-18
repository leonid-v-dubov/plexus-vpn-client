package ing.plexus.vpn.diagnostics

import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConnectFailureDiagnosticsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `failed connect evidence carries failure class and route taxonomy without credential-bearing fields`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val log = DiagnosticLog(context)
        val endpoint = Endpoint(
            id = "endpoint-id-must-not-leak",
            title = "endpoint-title-must-not-leak",
            protocol = TransportProtocol.VlessReality,
            server = "endpoint-host-must-not-leak",
            port = 443,
            uuid = "endpoint-uuid-must-not-leak",
            sni = "endpoint-sni-must-not-leak",
            publicKey = "endpoint-key-must-not-leak",
            routeClass = EndpointRouteClass.Direct,
            routeId = "reality-v6",
        )

        ConnectFailureDiagnostics.write(log, endpoint, ConnectFailureClass.TunnelVerification, terminal = true)
        ConnectFailureDiagnostics.write(log, endpoint, ConnectFailureClass.ConnectTimeout, terminal = false)

        val export = File(temporaryFolder.newFolder(), "export.txt")
        assertTrue(log.exportTo(export))
        val text = export.readText()
        assertTrue(text.contains("connect.failure"))
        assertTrue(text.contains("routeId=reality-v6"))
        assertTrue(text.contains("routeClass=direct"))
        assertTrue(text.contains("protocol=vlessreality"))
        assertTrue(text.contains("failureClass=tunnelverification"))
        assertTrue(text.contains("terminal=true"))
        assertTrue(text.contains("terminal=false"))
        assertFalse(text.contains("endpoint-id-must-not-leak"))
        assertFalse(text.contains("endpoint-title-must-not-leak"))
        assertFalse(text.contains("endpoint-host-must-not-leak"))
        assertFalse(text.contains("endpoint-uuid-must-not-leak"))
        assertFalse(text.contains("endpoint-sni-must-not-leak"))
        assertFalse(text.contains("endpoint-key-must-not-leak"))
    }
}
