package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PingWindowPolicyTest {

    private fun sample(ageSeconds: Long, rttMs: Long, now: Long = 10_000L) =
        EndpointPingSample(atEpochSeconds = now - ageSeconds, rttMs = rttMs)

    @Test
    fun `windowed minimum prefers the least-queued sample inside the window`() {
        val samples = listOf(
            sample(ageSeconds = 30, rttMs = 180),
            sample(ageSeconds = 120, rttMs = 42),
            sample(ageSeconds = 200, rttMs = 95),
        )

        assertEquals(42L, PingWindowPolicy.windowedMinMs(samples, nowEpochSeconds = 10_000L))
    }

    @Test
    fun `samples older than the window expire out of the minimum`() {
        val samples = listOf(
            sample(ageSeconds = PingWindowPolicy.WindowSeconds + 5, rttMs = 20),
            sample(ageSeconds = 60, rttMs = 90),
        )

        assertEquals(90L, PingWindowPolicy.windowedMinMs(samples, nowEpochSeconds = 10_000L))
    }

    @Test
    fun `a sample exactly at the window boundary is expired`() {
        val samples = listOf(
            sample(ageSeconds = PingWindowPolicy.WindowSeconds, rttMs = 20),
        )

        assertNull(PingWindowPolicy.windowedMinMs(samples, nowEpochSeconds = 10_000L))
    }

    @Test
    fun `genuine degradation surfaces once the good samples expire`() {
        val degraded = listOf(
            sample(ageSeconds = PingWindowPolicy.WindowSeconds + 100, rttMs = 30),
            sample(ageSeconds = 300, rttMs = 250),
            sample(ageSeconds = 60, rttMs = 260),
        )

        assertEquals(250L, PingWindowPolicy.windowedMinMs(degraded, nowEpochSeconds = 10_000L))
    }

    @Test
    fun `empty windows yield no value`() {
        assertNull(PingWindowPolicy.windowedMinMs(emptyList(), nowEpochSeconds = 10_000L))
    }

    @Test
    fun `trimmed drops only expired samples`() {
        val samples = listOf(
            sample(ageSeconds = 10, rttMs = 50),
            sample(ageSeconds = PingWindowPolicy.WindowSeconds + 1, rttMs = 40),
        )

        val trimmed = PingWindowPolicy.trimmed(samples, nowEpochSeconds = 10_000L)

        assertEquals(1, trimmed.size)
        assertEquals(50L, trimmed.single().rttMs)
    }
}
