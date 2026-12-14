package ing.plexus.vpn.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderBaselineControllerTest {
    @Test
    fun `eligible disconnected network is measured and cached`() = runTest {
        val saved = mutableListOf<Pair<String, Double>>()
        val published = mutableListOf<Pair<String, Double?>>()
        var measurements = 0
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { key, mbps -> saved += key to mbps },
            measureMbps = {
                measurements++
                42.0
            },
            tunnelActive = { false },
            onBaseline = { key, mbps -> published += key to mbps },
        )

        controller.refresh()
        runCurrent()

        assertEquals(1, measurements)
        assertEquals(listOf("wifi:a" to 42.0), saved)
        assertEquals(42.0, published.last().second)
    }

    @Test
    fun `refresh while the same measurement is active does not restart it`() = runTest {
        val gate = CompletableDeferred<Double>()
        var measurements = 0
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { _, _ -> },
            measureMbps = {
                measurements++
                gate.await()
            },
            tunnelActive = { false },
            onBaseline = { _, _ -> },
        )

        controller.refresh()
        runCurrent()
        controller.refresh()
        runCurrent()

        assertEquals(1, measurements)
        controller.cancel()
    }

    @Test
    fun `network change restarts the measurement for the new network`() = runTest {
        val gate = CompletableDeferred<Double>()
        var networkKey = "wifi:a"
        var measurements = 0
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { networkKey },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { _, _ -> },
            measureMbps = {
                measurements++
                gate.await()
            },
            tunnelActive = { false },
            onBaseline = { _, _ -> },
        )

        controller.refresh()
        runCurrent()
        networkKey = "cellular:b"
        controller.refresh()
        runCurrent()

        assertEquals(2, measurements)
        controller.cancel()
    }

    @Test
    fun `active tunnel prevents starting and cancels an active measurement`() = runTest {
        val gate = CompletableDeferred<Double>()
        var tunnelActive = false
        var measurements = 0
        var cancelled = false
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { _, _ -> },
            measureMbps = {
                measurements++
                try {
                    gate.await()
                } finally {
                    cancelled = true
                }
            },
            tunnelActive = { tunnelActive },
            onBaseline = { _, _ -> },
        )

        tunnelActive = true
        controller.refresh()
        runCurrent()
        assertEquals(0, measurements)

        tunnelActive = false
        controller.refresh()
        runCurrent()
        assertEquals(1, measurements)

        tunnelActive = true
        controller.refresh()
        runCurrent()
        assertTrue(cancelled)
    }

    @Test
    fun `late completion is not cached after the tunnel becomes active`() = runTest {
        val gate = CompletableDeferred<Double>()
        val saved = mutableListOf<Pair<String, Double>>()
        var tunnelActive = false
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { key, mbps -> saved += key to mbps },
            measureMbps = { gate.await() },
            tunnelActive = { tunnelActive },
            onBaseline = { _, _ -> },
        )

        controller.refresh()
        runCurrent()
        tunnelActive = true
        gate.complete(42.0)
        advanceUntilIdle()

        assertTrue(saved.isEmpty())
    }

    @Test
    fun `cancelled measurement cannot cache a late noncooperative completion`() = runTest {
        val gate = CompletableDeferred<Double>()
        val saved = mutableListOf<Pair<String, Double>>()
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { null },
            saveBaselineMbps = { key, mbps -> saved += key to mbps },
            measureMbps = {
                try {
                    gate.await()
                } catch (_: kotlinx.coroutines.CancellationException) {
                    42.0
                }
            },
            tunnelActive = { false },
            onBaseline = { _, _ -> },
        )

        controller.refresh()
        runCurrent()
        controller.cancel()
        advanceUntilIdle()

        assertTrue(saved.isEmpty())
    }

    @Test
    fun `cached baseline is published without another measurement`() = runTest {
        val published = mutableListOf<Pair<String, Double?>>()
        var measurements = 0
        val controller = ProviderBaselineController(
            scope = backgroundScope,
            currentNetworkKey = { "wifi:a" },
            networkAllowsBaseline = { true },
            cachedBaselineMbps = { 18.0 },
            saveBaselineMbps = { _, _ -> },
            measureMbps = {
                measurements++
                42.0
            },
            tunnelActive = { false },
            onBaseline = { key, mbps -> published += key to mbps },
        )

        controller.refresh()
        advanceUntilIdle()

        assertEquals(0, measurements)
        assertEquals(listOf("wifi:a" to 18.0), published)
    }
}
