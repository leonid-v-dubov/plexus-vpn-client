package ing.plexus.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnNotificationUpdatePolicyTest {
    @Test
    fun backgroundRepaintsAreMuchCoarserThanInteractiveOnes() {
        assertEquals(5_000L, VpnNotificationUpdatePolicy.updateDelayMs(screenInteractive = true))
        assertEquals(300_000L, VpnNotificationUpdatePolicy.updateDelayMs(screenInteractive = false))
        assertTrue(
            "screen-off cosmetic repaints must not keep the notification path hot",
            VpnNotificationUpdatePolicy.updateDelayMs(false) >=
                VpnNotificationUpdatePolicy.updateDelayMs(true) * 30,
        )
    }
}
