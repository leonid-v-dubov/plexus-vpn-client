package ing.plexus.vpn.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InternetBaselineProberTest {
    @Test
    fun `classification keeps dead and unknown internet distinct`() {
        assertEquals(
            InternetBaselineState.Global,
            InternetBaselineProber.classify(BaselineGroupOutcome.Success, BaselineGroupOutcome.Unknown),
        )
        assertEquals(
            InternetBaselineState.RuOnly,
            InternetBaselineProber.classify(BaselineGroupOutcome.Failure, BaselineGroupOutcome.Success),
        )
        assertEquals(
            InternetBaselineState.None,
            InternetBaselineProber.classify(BaselineGroupOutcome.Failure, BaselineGroupOutcome.Failure),
        )
        assertEquals(
            InternetBaselineState.Unknown,
            InternetBaselineProber.classify(BaselineGroupOutcome.Failure, BaselineGroupOutcome.Unknown),
        )
    }

    @Test
    fun protectObservesMaterializedSocketsBeforeConnect() {
        val boundStates = mutableListOf<Boolean>()

        InternetBaselineProber(
            globalTargets = listOf("global.invalid"),
            ruTargets = listOf("ru.invalid"),
        ).probe(timeoutMs = 1_000) { socket ->
            boundStates += socket.isBound
            false
        }

        assertTrue(boundStates.isNotEmpty())
        assertTrue(boundStates.all { it })
    }
}
