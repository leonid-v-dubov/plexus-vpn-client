package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EarlyTunnelDeathPolicyTest {
    @Test
    fun deathInsideTheWindowCountsAsEarly() {
        assertTrue(EarlyTunnelDeathPolicy.isEarlyDeath(0L))
        assertTrue(EarlyTunnelDeathPolicy.isEarlyDeath(45_000L))
        assertTrue(EarlyTunnelDeathPolicy.isEarlyDeath(EarlyTunnelDeathPolicy.DeathWindowMs))
    }

    @Test
    fun deathBeyondTheWindowStaysOrdinaryEvidence() {
        assertFalse(EarlyTunnelDeathPolicy.isEarlyDeath(EarlyTunnelDeathPolicy.DeathWindowMs + 1))
        assertFalse(EarlyTunnelDeathPolicy.isEarlyDeath(10L * 60L * 1000L))
    }
}
