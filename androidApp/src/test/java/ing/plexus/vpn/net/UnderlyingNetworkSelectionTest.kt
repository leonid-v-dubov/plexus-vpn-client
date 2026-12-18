package ing.plexus.vpn.net

import ing.plexus.vpn.net.UnderlyingNetworkSelection.Candidate
import ing.plexus.vpn.net.UnderlyingNetworkSelection.Transport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnderlyingNetworkSelectionTest {

    @Test
    fun `validated wifi without ipv6 beats validated cellular with ipv6`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Cellular, hasGlobalIpv6 = true),
            Candidate(validated = true, transport = Transport.Wifi, hasGlobalIpv6 = false),
        )

        assertFalse(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates))
    }

    @Test
    fun `unvalidated wifi loses to validated cellular`() {
        // Captive or internet-less wifi must not decide the shape: the system
        // routes over cellular, so protected sockets ride cellular too.
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Cellular, hasGlobalIpv6 = true),
            Candidate(validated = false, transport = Transport.Wifi, hasGlobalIpv6 = false),
        )

        assertTrue(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates))
    }

    @Test
    fun `cellular ipv6 shapes the interface when it is the only network`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Cellular, hasGlobalIpv6 = true),
        )

        assertTrue(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates))
    }

    @Test
    fun `wifi ipv6 shapes the interface when wifi leads`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Cellular, hasGlobalIpv6 = false),
            Candidate(validated = true, transport = Transport.Wifi, hasGlobalIpv6 = true),
        )

        assertTrue(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates))
    }

    @Test
    fun `ethernet outranks wifi inside the same validation state`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Wifi, hasGlobalIpv6 = false),
            Candidate(validated = true, transport = Transport.Ethernet, hasGlobalIpv6 = true),
        )

        assertTrue(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(candidates))
    }

    @Test
    fun `no networks means no ipv6 and no rebuild`() {
        assertFalse(UnderlyingNetworkSelection.ipv6AvailableOnProtectedPath(emptyList()))
        assertFalse(UnderlyingNetworkSelection.hasUsableNetwork(emptyList()))
        assertFalse(
            "a total outage must not trigger shape churn",
            UnderlyingNetworkSelection.shapeMismatchRebuildRequired(
                interfaceIpv6Enabled = true,
                candidates = emptyList(),
            ),
        )
    }

    @Test
    fun `cellular v6 to wifi v4 transition requires rebuild`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Wifi, hasGlobalIpv6 = false),
        )

        assertTrue(
            UnderlyingNetworkSelection.shapeMismatchRebuildRequired(
                interfaceIpv6Enabled = true,
                candidates = candidates,
            ),
        )
    }

    @Test
    fun `wifi v4 to cellular v6 transition requires rebuild`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Cellular, hasGlobalIpv6 = true),
        )

        assertTrue(
            UnderlyingNetworkSelection.shapeMismatchRebuildRequired(
                interfaceIpv6Enabled = false,
                candidates = candidates,
            ),
        )
    }

    @Test
    fun `matching shape never rebuilds`() {
        val candidates = listOf(
            Candidate(validated = true, transport = Transport.Wifi, hasGlobalIpv6 = true),
        )

        assertFalse(
            UnderlyingNetworkSelection.shapeMismatchRebuildRequired(
                interfaceIpv6Enabled = true,
                candidates = candidates,
            ),
        )
    }
}
