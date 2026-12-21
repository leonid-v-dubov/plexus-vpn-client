package ing.plexus.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ProbeHardBudgetTest {

    @Test
    fun `block that returns in time yields its value without abandonment`() {
        val abandoned = AtomicBoolean()
        val timedOut = AtomicBoolean()

        val result = ProbeHardBudget.run(
            timeoutMs = 5_000L,
            graceMs = 1_000L,
            threadName = "probe-hard-budget-test",
            fallback = "fallback",
            onAbandoned = { abandoned.set(true) },
            onTimeout = { timedOut.set(true) },
        ) {
            "probe-value"
        }

        assertEquals("probe-value", result)
        assertFalse(abandoned.get())
        assertFalse(timedOut.get())
    }

    @Test
    fun `block that throws yields the fallback without abandonment`() {
        val abandoned = AtomicBoolean()

        val result = ProbeHardBudget.run(
            timeoutMs = 5_000L,
            graceMs = 1_000L,
            threadName = "probe-hard-budget-test",
            fallback = "fallback",
            onAbandoned = { abandoned.set(true) },
        ) {
            throw RuntimeException("probe failed")
        }

        assertEquals("fallback", result)
        assertFalse(abandoned.get())
    }

    @Test
    fun `block that hangs yields the fallback within the hard budget`() {
        val abandoned = AtomicBoolean()
        val timedOut = AtomicBoolean()
        val started = System.nanoTime()

        val result = ProbeHardBudget.run(
            timeoutMs = 100L,
            graceMs = 100L,
            threadName = "probe-hard-budget-test",
            fallback = "fallback",
            onAbandoned = { abandoned.set(true) },
            onTimeout = { timedOut.set(true) },
        ) {
            CountDownLatch(1).await(60, TimeUnit.SECONDS)
            "probe-value"
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertEquals("fallback", result)
        assertTrue(abandoned.get())
        assertTrue(timedOut.get())
        assertTrue("hard budget overrun: ${elapsedMs}ms", elapsedMs < 10_000L)
    }
}
