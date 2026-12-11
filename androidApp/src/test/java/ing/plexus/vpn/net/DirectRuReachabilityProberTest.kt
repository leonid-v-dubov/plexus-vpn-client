package ing.plexus.vpn.net

import org.junit.Assert.assertTrue
import org.junit.Test

class DirectRuReachabilityProberTest {
    @Test
    fun protectObservesMaterializedSocketsBeforeConnect() {
        val boundStates = mutableListOf<Boolean>()

        DirectRuReachabilityProber().probe(timeoutMs = 1_000) { socket ->
            boundStates += socket.isBound
            false
        }

        assertTrue(boundStates.isNotEmpty())
        assertTrue(boundStates.all { it })
    }
}
