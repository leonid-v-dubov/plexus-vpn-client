package ing.plexus.vpn.net

import org.junit.Assert.assertEquals
import org.junit.Test

class PhysicalNetworkSelectionTest {
    private fun wifi(isActive: Boolean = false, hasInternet: Boolean = true) =
        PhysicalNetworkSignals(
            transport = PhysicalNetworkSignals.Transport.Wifi,
            hasInternet = hasInternet,
            isVpn = false,
            isActive = isActive,
        )

    private fun cellular(isActive: Boolean = false, hasInternet: Boolean = true) =
        PhysicalNetworkSignals(
            transport = PhysicalNetworkSignals.Transport.Cellular,
            hasInternet = hasInternet,
            isVpn = false,
            isActive = isActive,
        )

    @Test
    fun `empty inventory is offline`() {
        assertEquals(-1, selectEffectivePhysicalNetwork(emptyList()))
    }

    @Test
    fun `present wifi is not offline even when unvalidated`() {
        // NET_CAPABILITY_VALIDATED deliberately never enters the signals: an
        // unvalidated-but-present network is the normal censorship contour and
        // must still be swept, never read as offline.
        assertEquals(0, selectEffectivePhysicalNetwork(listOf(wifi())))
    }

    @Test
    fun `present cellular is not offline`() {
        assertEquals(0, selectEffectivePhysicalNetwork(listOf(cellular())))
    }

    @Test
    fun `own vpn interface alone still reads as offline`() {
        val vpn = PhysicalNetworkSignals(
            transport = PhysicalNetworkSignals.Transport.Other,
            hasInternet = true,
            isVpn = true,
            isActive = true,
        )

        assertEquals(-1, selectEffectivePhysicalNetwork(listOf(vpn)))
    }

    @Test
    fun `wifi wins over cellular regardless of capability`() {
        assertEquals(
            0,
            selectEffectivePhysicalNetwork(listOf(wifi(hasInternet = false), cellular())),
        )
    }

    @Test
    fun `any cellular wins over the active default network`() {
        val signals = listOf(
            cellular(hasInternet = false),
            PhysicalNetworkSignals(
                transport = PhysicalNetworkSignals.Transport.Ethernet,
                hasInternet = true,
                isVpn = false,
                isActive = true,
            ),
        )

        assertEquals(0, selectEffectivePhysicalNetwork(signals))
    }

    @Test
    fun `active default is the last fallback`() {
        val signals = listOf(
            PhysicalNetworkSignals(
                transport = PhysicalNetworkSignals.Transport.Other,
                hasInternet = false,
                isVpn = false,
                isActive = false,
            ),
            PhysicalNetworkSignals(
                transport = PhysicalNetworkSignals.Transport.Ethernet,
                hasInternet = true,
                isVpn = false,
                isActive = true,
            ),
        )

        assertEquals(1, selectEffectivePhysicalNetwork(signals))
    }

    @Test
    fun `active vpn default cannot masquerade as the physical path`() {
        val signals = listOf(
            PhysicalNetworkSignals(
                transport = PhysicalNetworkSignals.Transport.Other,
                hasInternet = true,
                isVpn = true,
                isActive = true,
            ),
            wifi(),
        )

        assertEquals(1, selectEffectivePhysicalNetwork(signals))
    }
}
