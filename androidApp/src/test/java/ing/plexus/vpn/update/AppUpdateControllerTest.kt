package ing.plexus.vpn.update

import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateControllerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: FakeAndroidContext
    private lateinit var preferences: FakeSharedPreferences
    private lateinit var controller: AppUpdateController

    @Before
    fun setUp() {
        context = FakeAndroidContext(temporaryFolder.newFolder())
        controller = AppUpdateController(context)
        preferences = context.getSharedPreferences("app_update", 0) as FakeSharedPreferences
    }

    @Test
    fun `discovered update restores persisted newer version`() {
        seedDiscoveredUpdate(versionCode = 20)

        val update = controller.discoveredUpdate(
            currentVersionCode = 19,
            supportedAbis = listOf("arm64-v8a"),
        )

        assertEquals("0.4.0", update?.version)
        assertEquals(20, update?.versionCode)
        assertEquals("arm64-v8a", update?.abi)
        assertEquals("plexus-vpn-0.4.0-arm64-v8a.apk", update?.artifact?.fileName)
        assertEquals("https://api.plexus.ing/downloads", update?.downloadBaseUrl)
    }

    @Test
    fun `discovered update ignores versions already installed`() {
        seedDiscoveredUpdate(versionCode = 19)

        assertNull(
            controller.discoveredUpdate(
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun `discovered update ignores artifacts unsupported by device abis`() {
        seedDiscoveredUpdate(versionCode = 20, abi = "armeabi-v7a")

        assertNull(
            controller.discoveredUpdate(
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun `discovered update rejects malformed persisted values`() {
        seedDiscoveredUpdate(versionCode = 20, downloadBaseUrl = "https://evil.example/downloads")

        assertNull(
            controller.discoveredUpdate(
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun `unnotified discovered update is visible to service notification gate`() {
        seedDiscoveredUpdate(versionCode = 20)
        val notifier = AppUpdateNotifier(context)

        assertTrue(
            notifier.hasUnnotifiedDiscoveredUpdate(
                controller = controller,
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            ),
        )

        preferences.edit().putInt("notified_version_code", 20).commit()

        assertFalse(
            notifier.hasUnnotifiedDiscoveredUpdate(
                controller = controller,
                currentVersionCode = 19,
                supportedAbis = listOf("arm64-v8a"),
            ),
        )
    }

    @Test
    fun `successful checks pace next fetch for one hour`() {
        controller.noteUpdateCheckAttempt(nowMs = 10_000L, succeeded = true)

        assertFalse(controller.updateCheckDue(10_000L + 59L * 60L * 1000L))
        assertTrue(controller.updateCheckDue(10_000L + 60L * 60L * 1000L))
    }

    @Test
    fun `failed checks pace retry for ten minutes`() {
        controller.noteUpdateCheckAttempt(nowMs = 10_000L, succeeded = false)

        assertFalse(controller.updateCheckDue(10_000L + 9L * 60L * 1000L))
        assertTrue(controller.updateCheckDue(10_000L + 10L * 60L * 1000L))
    }

    private fun seedDiscoveredUpdate(
        versionCode: Int,
        abi: String = "arm64-v8a",
        downloadBaseUrl: String = "https://api.plexus.ing/downloads",
    ) {
        preferences.edit()
            .putString("discovered_version", "0.4.0")
            .putInt("discovered_version_code", versionCode)
            .putString("discovered_abi", abi)
            .putString("discovered_file_name", "plexus-vpn-0.4.0-arm64-v8a.apk")
            .putString("discovered_sha256", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            .putLong("discovered_size_bytes", 12_345_678L)
            .putString("discovered_download_base_url", downloadBaseUrl)
            .commit()
    }
}
