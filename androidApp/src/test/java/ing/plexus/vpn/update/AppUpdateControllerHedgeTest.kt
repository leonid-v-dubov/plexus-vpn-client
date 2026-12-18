package ing.plexus.vpn.update

import ing.plexus.vpn.FakeAndroidContext
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pins the hedged fallback behaviour of the manifest check: a stalled
 * primary must never again eat the whole check budget, a fast primary failure
 * must release the fallback immediately, and a deciding primary must keep the
 * fallback parked so the common path costs exactly one fetch. Virtual time
 * makes the race deterministic. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateControllerHedgeTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: FakeAndroidContext

    @Before
    fun setUp() {
        context = FakeAndroidContext(temporaryFolder.newFolder())
    }

    private class ScriptedFetcher(
        val primary: suspend () -> String,
        val fallback: suspend () -> String,
    ) {
        val invocations = mutableListOf<Pair<String, Long>>()
        var clock: () -> Long = { 0L }

        fun asFetcher(): AppUpdateController.ManifestFetcher = AppUpdateController.ManifestFetcher { url ->
            val host = if (url.contains("ru.api")) "fallback" else "primary"
            invocations += host to clock()
            val body = if (host == "fallback") fallback() else primary()
            AppUpdateController.FetchResponse(200, body, body.length)
        }
    }

    private fun controller(
        fetcher: AppUpdateController.ManifestFetcher,
        hedgeDelayMs: Long = 1_000L,
        perHostBudgetMs: Long = 5_000L,
    ) = AppUpdateController(
        context = context,
        fetcher = fetcher,
        hedgeDelayMs = hedgeDelayMs,
        perHostBudgetMs = perHostBudgetMs,
        signatureVerifier = { true },
    )

    private fun manifest(versionCode: Int) = """
        {
          "version": "9.9.9",
          "versionCode": $versionCode,
          "artifacts": {
            "arm64-v8a": {
              "file": "plexus-vpn-9.9.9-full-arm64-v8a.apk",
              "sha256": "c75a95375120276ae148f01f99f437e654bdb8ea819e587e317e0925ad9c733e",
              "sizeBytes": 46045584
            }
          }
        }
    """.trimIndent()

    @Test
    fun `fallback decides when the primary stalls past the hedge window`() = runTest {
        val scripted = ScriptedFetcher(
            primary = {
                delay(60_000L)
                manifest(99)
            },
            fallback = { manifest(20) },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals(20, update?.versionCode)
        assertEquals("https://ru.api.plexus.ing/downloads", update?.downloadBaseUrl)
        val fallbackStartedAt = scripted.invocations.first { it.first == "fallback" }.second
        assertTrue("fallback must start at the hedge window, not after the stalled primary", fallbackStartedAt <= 1_000L)
    }

    @Test
    fun `fallback starts immediately when the primary fails fast`() = runTest {
        val scripted = ScriptedFetcher(
            primary = {
                delay(50L)
                throw IOException("primary refused")
            },
            fallback = { manifest(20) },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals(20, update?.versionCode)
        val fallbackStartedAt = scripted.invocations.first { it.first == "fallback" }.second
        assertTrue("fallback must start on the fast failure, not wait for the hedge window", fallbackStartedAt < 1_000L)
    }

    @Test
    fun `deciding primary keeps the fallback parked`() = runTest {
        val scripted = ScriptedFetcher(
            primary = {
                delay(50L)
                manifest(20)
            },
            fallback = { manifest(99) },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals(20, update?.versionCode)
        assertEquals("https://api.plexus.ing/downloads", update?.downloadBaseUrl)
        assertTrue(
            "fallback must never fetch once the primary decided",
            scripted.invocations.none { it.first == "fallback" },
        )
    }

    @Test
    fun `up-to-date answer from the fallback still decides the race`() = runTest {
        val scripted = ScriptedFetcher(
            primary = {
                delay(60_000L)
                manifest(99)
            },
            fallback = { manifest(19) },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertNull(update)
    }

    @Test
    fun `check fails fast when both hosts stall beyond their per-host budget`() = runTest {
        val scripted = ScriptedFetcher(
            primary = {
                delay(600_000L)
                manifest(99)
            },
            fallback = {
                delay(600_000L)
                manifest(99)
            },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())
        val startedAt = currentTime

        try {
            controller.checkForUpdate(
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            )
            fail("stalled hosts must surface as a failure")
        } catch (expected: IOException) {
            // expected: both attempts time out and the aggregated failure propagates
        }

        val elapsed = currentTime - startedAt
        assertTrue(
            "per-host budgets must bound the whole check far below the old unstoppable 40s+ blocks, was ${elapsed}ms",
            elapsed <= 1_000L + 5_000L + 5_000L,
        )
    }

    @Test
    fun `unsigned or malformed primary answers never outrank the fallback`() = runTest {
        val scripted = ScriptedFetcher(
            primary = { "not a manifest at all" },
            fallback = { manifest(20) },
        )
        scripted.clock = { currentTime }
        val controller = controller(scripted.asFetcher())

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals(20, update?.versionCode)
    }

    @Test
    fun `signature verification applies on every host path`() = runTest {
        val scripted = ScriptedFetcher(
            primary = { manifest(42) },
            fallback = { manifest(20) },
        )
        scripted.clock = { currentTime }
        val controller = AppUpdateController(
            context = context,
            fetcher = scripted.asFetcher(),
            hedgeDelayMs = 1_000L,
            perHostBudgetMs = 5_000L,
            signatureVerifier = { manifest -> manifest.versionCode == 20 },
        )

        val update = controller.checkForUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals(
            "the primary's higher but wrongly signed version must lose to the fallback's authentic one",
            20,
            update?.versionCode,
        )
    }
}
