package ing.plexus.vpn.vkturnharvest

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VkTurnCredentialCacheTest {
    private class FakeHarvester(
        private val delayMs: Long = 0,
    ) : VkTurnHarvester {
        val outcomes = ArrayDeque<HarvestOutcome>()
        var calls = 0

        override suspend fun harvest(context: Context, timeoutMs: Long): HarvestOutcome {
            calls += 1
            if (delayMs > 0) delay(delayMs)
            return outcomes.removeFirst()
        }
    }

    private val context = ContextWrapper(null)

    @Test
    fun `cached success is reused inside the refresh window`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        harvester.outcomes += success(harvestedAt = 1_000, expiresAt = 31_000)
        val cache = cache(harvester) { now }

        val first = cache.credential(context)
        now += 10
        val second = cache.credential(context)

        assertTrue(first is HarvestOutcome.Success)
        assertSame(first, second)
        assertEquals(1, harvester.calls)
    }

    @Test
    fun `refresh age forces a new harvest`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        harvester.outcomes += success(harvestedAt = 1_000, expiresAt = 40_000)
        harvester.outcomes += success(harvestedAt = 22_600, expiresAt = 60_000)
        val cache = cache(harvester) { now }

        cache.credential(context)
        now = 22_600
        val refreshed = cache.credential(context)

        assertTrue(refreshed is HarvestOutcome.Success)
        assertEquals(22_600L, (refreshed as HarvestOutcome.Success).credential.harvestedAtEpochSec)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `expiry margin forces a new harvest`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        harvester.outcomes += success(harvestedAt = 1_000, expiresAt = 1_500)
        harvester.outcomes += success(harvestedAt = 1_010, expiresAt = 30_000)
        val cache = cache(harvester) { now }

        cache.credential(context)
        now = 1_010
        cache.credential(context)

        assertEquals(2, harvester.calls)
    }

    @Test
    fun `ordinary failure backs off for thirty seconds`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        val failure = HarvestOutcome.Failure.Network("auth-guest: IOException")
        harvester.outcomes += failure
        val cache = cache(harvester) { now }

        assertEquals(failure, cache.credential(context))
        now += 29
        assertEquals(failure, cache.credential(context))
        assertEquals(1, harvester.calls)
        harvester.outcomes += success(harvestedAt = now + 2, expiresAt = 31_000)
        now += 2
        assertTrue(cache.credential(context) is HarvestOutcome.Success)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `anti bot failure backs off for thirty minutes`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        val failure = HarvestOutcome.Failure.AntiBot("auth-guest: challenge-response")
        harvester.outcomes += failure
        val cache = cache(harvester) { now }

        assertEquals(failure, cache.credential(context))
        now += 1_799
        assertEquals(failure, cache.credential(context))
        assertEquals(1, harvester.calls)
        harvester.outcomes += success(harvestedAt = now + 1, expiresAt = 31_000)
        now += 1
        assertTrue(cache.credential(context) is HarvestOutcome.Success)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `failed refresh returns still valid old credential`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        val old = success(harvestedAt = 1_000, expiresAt = 40_000)
        harvester.outcomes += old
        harvester.outcomes += HarvestOutcome.Failure.Network("auth-guest: IOException")
        val cache = cache(harvester) { now }

        cache.credential(context)
        now += 21_600
        val outcome = cache.credential(context)

        assertSame(old, outcome)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `allocation failure invalidates only sufficiently old credentials`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        harvester.outcomes += success(harvestedAt = 1_000, expiresAt = 40_000)
        harvester.outcomes += success(harvestedAt = 1_120, expiresAt = 40_000)
        val cache = cache(harvester) { now }

        cache.credential(context)
        now = 1_010
        cache.reportAllocationFailure()
        cache.credential(context)
        assertEquals(1, harvester.calls)

        now = 1_120
        cache.reportAllocationFailure()
        cache.credential(context)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `clear drops cached credential and failure backoff`() = runBlocking {
        var now = 1_000L
        val harvester = FakeHarvester()
        harvester.outcomes += HarvestOutcome.Failure.Network("auth-guest: IOException")
        harvester.outcomes += success(harvestedAt = 1_001, expiresAt = 31_000)
        val cache = cache(harvester) { now }

        cache.credential(context)
        cache.clear()
        now += 1
        assertTrue(cache.credential(context) is HarvestOutcome.Success)
        assertEquals(2, harvester.calls)
    }

    @Test
    fun `concurrent callers share one harvest`() = runBlocking {
        val now = 1_000L
        val harvester = FakeHarvester(delayMs = 50)
        harvester.outcomes += success(harvestedAt = 1_000, expiresAt = 31_000)
        val cache = cache(harvester) { now }

        val outcomes = List(8) {
            async(Dispatchers.Default) { cache.credential(context) }
        }.awaitAll()

        assertEquals(1, harvester.calls)
        assertTrue(outcomes.all { it is HarvestOutcome.Success })
    }

    @Test
    fun `shim json contains exactly escaped username and credential`() {
        val credential = VkTurnCredential(
            urls = emptyList(),
            username = """user"with\escapes""",
            credential = """credential"with\escapes""",
            expiresAtEpochSec = 2,
            harvestedAtEpochSec = 1,
        )

        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(credential.toShimCredentialJson()).jsonObject

        assertEquals(setOf("username", "credential"), parsed.keys)
        assertEquals(credential.username, parsed.getValue("username").jsonPrimitive.content)
        assertEquals(credential.credential, parsed.getValue("credential").jsonPrimitive.content)
    }

    private fun cache(
        harvester: FakeHarvester,
        clock: () -> Long,
    ) = VkTurnCredentialCache(harvester = harvester, nowEpochSec = clock)

    private fun success(harvestedAt: Long, expiresAt: Long): HarvestOutcome.Success = HarvestOutcome.Success(
        VkTurnCredential(
            urls = listOf("turn:192.0.2.1:19302"),
            username = "$expiresAt:user",
            credential = "cached-test-credential",
            expiresAtEpochSec = expiresAt,
            harvestedAtEpochSec = harvestedAt,
        ),
        elapsedMs = 1,
    )
}
