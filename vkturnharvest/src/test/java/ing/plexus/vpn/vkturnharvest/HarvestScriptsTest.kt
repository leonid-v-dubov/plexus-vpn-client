package ing.plexus.vpn.vkturnharvest

import ing.plexus.vpn.vkturnharvest.internal.HarvestScripts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarvestScriptsTest {
    @Test
    fun `hook binds randomized bridge coordinates`() {
        val script = HarvestScripts.hook("Bridge123", "token-456")

        assertTrue(script.contains("var bridgeName = 'Bridge123';"))
        assertTrue(script.contains("var expectedToken = 'token-456';"))
        assertFalse(script.contains("__PLEXUS_BRIDGE_NAME__"))
        assertFalse(script.contains("__PLEXUS_TOKEN__"))
    }

    @Test
    fun `chain carries the recon documented stages`() {
        val script = HarvestScripts.chain("Bridge123", "token-456")

        assertTrue(script.contains("rapi/auth/guest"))
        assertTrue(script.contains("wim/aim/startSession"))
        assertTrue(script.contains("rapi/okcalls/getAuthToken"))
        assertTrue(script.contains("auth.anonymLogin"))
        assertTrue(script.contains("vchat.startConversation"))
        assertTrue(script.contains("createJoinLink"))
        assertFalse(script.contains("__PLEXUS_BRIDGE_NAME__"))
        assertFalse(script.contains("__PLEXUS_TOKEN__"))
    }
}
