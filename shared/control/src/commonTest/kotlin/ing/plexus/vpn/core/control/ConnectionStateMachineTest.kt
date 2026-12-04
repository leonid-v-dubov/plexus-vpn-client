package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionStateMachineTest {
    @Test
    fun transitionsThroughTheProofPath() {
        val machine = ConnectionStateMachine()
        machine.selecting("reality-msk")
        machine.connecting("reality-msk")
        machine.connected("reality-msk", 10)
        assertEquals(ConnectionPhase.Connected, machine.snapshot.phase)
        machine.stopped("reality-msk")
        assertEquals(ConnectionPhase.Stopped, machine.snapshot.phase)
    }
}
