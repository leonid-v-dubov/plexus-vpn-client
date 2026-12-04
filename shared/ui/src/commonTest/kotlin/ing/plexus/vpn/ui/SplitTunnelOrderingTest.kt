package ing.plexus.vpn.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class SplitTunnelOrderingTest {
    @Test
    fun excludedAppsStayInOriginalOrderAtTop() {
        val apps = listOf(
            SplitTunnelAppChoice("com.example.alpha", "Alpha"),
            SplitTunnelAppChoice("com.example.beta", "Beta"),
            SplitTunnelAppChoice("com.example.delta", "Delta"),
            SplitTunnelAppChoice("com.example.gamma", "Gamma"),
        )

        val ordered = orderSplitTunnelApps(
            apps,
            setOf("com.example.gamma", "com.example.alpha"),
        )

        assertEquals(
            listOf(
                "com.example.alpha",
                "com.example.gamma",
                "com.example.beta",
                "com.example.delta",
            ),
            ordered.map { it.packageName },
        )
    }

    @Test
    fun emptyExclusionsKeepOriginalOrder() {
        val apps = listOf(
            SplitTunnelAppChoice("com.example.beta", "Beta"),
            SplitTunnelAppChoice("com.example.alpha", "Alpha"),
        )

        assertEquals(apps, orderSplitTunnelApps(apps, emptySet()))
    }
}
