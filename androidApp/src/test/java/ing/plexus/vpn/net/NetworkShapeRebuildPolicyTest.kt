package ing.plexus.vpn.net

import ing.plexus.vpn.net.UnderlyingNetworkSelection.Candidate
import ing.plexus.vpn.net.UnderlyingNetworkSelection.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkShapeRebuildPolicyTest {

    @Test
    fun `overadvertised ipv6 rebuild requires persistence across evaluations`() {
        val policy = NetworkShapeRebuildPolicy()
        val candidates = listOf(cellular(hasGlobalIpv6 = false))

        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 0).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 3_000).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 6_000).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 9_000).rebuildRequired)
        assertTrue(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 12_000).rebuildRequired)
    }

    @Test
    fun `shape match resets the pending mismatch so short flaps never rebuild`() {
        val policy = NetworkShapeRebuildPolicy()
        val v4 = listOf(cellular(hasGlobalIpv6 = false))
        val v6 = listOf(cellular(hasGlobalIpv6 = true))

        assertFalse(evaluate(policy, interfaceIpv6 = true, v4, nowMs = 0).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, v4, nowMs = 3_000).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, v6, nowMs = 6_000).rebuildRequired)
        assertEquals(null, policy.pendingMismatchKind)
        assertFalse(evaluate(policy, interfaceIpv6 = true, v4, nowMs = 9_000).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, v4, nowMs = 12_000).rebuildRequired)
    }

    @Test
    fun `missing ipv6 capability uses the longer conservative-upgrade damping`() {
        val policy = NetworkShapeRebuildPolicy()
        val candidates = listOf(wifi(hasGlobalIpv6 = true))

        assertFalse(evaluate(policy, interfaceIpv6 = false, candidates, nowMs = 0).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = false, candidates, nowMs = 20_000).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = false, candidates, nowMs = 40_000).rebuildRequired)
        assertTrue(evaluate(policy, interfaceIpv6 = false, candidates, nowMs = 60_000).rebuildRequired)
    }

    @Test
    fun `post rebuild holddown defers an immediate flip back`() {
        val policy = NetworkShapeRebuildPolicy()
        val candidates = listOf(cellular(hasGlobalIpv6 = false))

        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 0, lastRebuildAtMs = 0).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, candidates, nowMs = 5_000, lastRebuildAtMs = 0).rebuildRequired)
        val otherwiseDue = evaluate(
            policy,
            interfaceIpv6 = true,
            candidates,
            nowMs = 10_000,
            lastRebuildAtMs = 0,
        )
        assertFalse(otherwiseDue.rebuildRequired)
        assertTrue(otherwiseDue.holddownRemainingMs > 0)

        assertTrue(
            evaluate(
                policy,
                interfaceIpv6 = true,
                candidates,
                nowMs = 30_000,
                lastRebuildAtMs = 0,
            ).rebuildRequired,
        )
    }

    @Test
    fun `total network loss never counts as shape evidence`() {
        val policy = NetworkShapeRebuildPolicy()

        repeat(6) { index ->
            assertFalse(
                evaluate(
                    policy,
                    interfaceIpv6 = true,
                    candidates = emptyList(),
                    nowMs = index * 3_000L,
                ).rebuildRequired,
            )
        }
        assertEquals(null, policy.pendingMismatchKind)
    }


    @Test
    fun `unvalidated selected network never counts as shape evidence`() {
        val policy = NetworkShapeRebuildPolicy()
        val candidates = listOf(
            Candidate(
                validated = false,
                transport = Transport.Wifi,
                hasGlobalIpv6 = false,
            ),
        )

        repeat(6) { index ->
            assertFalse(
                evaluate(
                    policy,
                    interfaceIpv6 = true,
                    candidates = candidates,
                    nowMs = index * 3_000L,
                ).rebuildRequired,
            )
        }
        assertEquals(null, policy.pendingMismatchKind)
    }


    @Test
    fun `unusable evidence is neutral instead of resetting pending persistence`() {
        val policy = NetworkShapeRebuildPolicy()
        val validV4 = listOf(cellular(hasGlobalIpv6 = false))
        val unvalidatedV4 = listOf(
            Candidate(
                validated = false,
                transport = Transport.Wifi,
                hasGlobalIpv6 = false,
            ),
        )

        assertFalse(evaluate(policy, interfaceIpv6 = true, validV4, nowMs = 0).rebuildRequired)
        assertFalse(evaluate(policy, interfaceIpv6 = true, validV4, nowMs = 3_000).rebuildRequired)
        val neutral = evaluate(policy, interfaceIpv6 = true, unvalidatedV4, nowMs = 6_000)
        assertFalse(neutral.rebuildRequired)
        assertFalse(neutral.evidenceUsable)
        assertEquals(NetworkShapeRebuildPolicy.MismatchKind.OveradvertisedIpv6, policy.pendingMismatchKind)
        assertTrue(evaluate(policy, interfaceIpv6 = true, validV4, nowMs = 12_000).rebuildRequired)
    }

    private fun evaluate(
        policy: NetworkShapeRebuildPolicy,
        interfaceIpv6: Boolean,
        candidates: List<Candidate>,
        nowMs: Long,
        lastRebuildAtMs: Long = -1L,
    ) = policy.evaluate(
        interfaceIpv6Enabled = interfaceIpv6,
        candidates = candidates,
        nowMs = nowMs,
        lastRebuildAtMs = lastRebuildAtMs,
    )

    private fun cellular(hasGlobalIpv6: Boolean) = Candidate(
        validated = true,
        transport = Transport.Cellular,
        hasGlobalIpv6 = hasGlobalIpv6,
    )

    private fun wifi(hasGlobalIpv6: Boolean) = Candidate(
        validated = true,
        transport = Transport.Wifi,
        hasGlobalIpv6 = hasGlobalIpv6,
    )
}
