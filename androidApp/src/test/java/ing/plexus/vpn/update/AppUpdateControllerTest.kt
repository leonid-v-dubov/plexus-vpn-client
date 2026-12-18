package ing.plexus.vpn.update

import ing.plexus.vpn.FakeAndroidContext
import ing.plexus.vpn.FakeSharedPreferences
import ing.plexus.vpn.core.api.AppUpdateArtifact
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun `download preparation prefers direct edge host only for active tunnel`() {
        val update = update(downloadBaseUrl = "https://ru.api.plexus.ing/downloads")

        val directNetwork = controller.prepareDownload(update)
        val tunnelActive = controller.prepareDownload(update, preferTunnelLocalArtifactHost = true)

        assertEquals("https://ru.api.plexus.ing/downloads", directNetwork.downloadBaseUrl)
        assertEquals("https://api.plexus.ing/downloads", tunnelActive.downloadBaseUrl)
        assertEquals(
            listOf(
                "https://api.plexus.ing/downloads/plexus-vpn-0.4.0-arm64-v8a.apk",
                "https://ru.api.plexus.ing/downloads/plexus-vpn-0.4.0-arm64-v8a.apk",
            ),
            controller.artifactDownloadUrls(tunnelActive),
        )
    }

    @Test
    fun `stored download state and progress come from current chunk files`() {
        val sizeBytes = 100L
        val stored = controller.prepareDownload(update(sizeBytes = sizeBytes))

        assertEquals(AppUpdateController.DownloadStatus.Pending, controller.queryDownload(stored).status)
        controller.noteDownloadStarted()
        val ranges = UpdateDownloadChunks.ranges(sizeBytes)
        val partialLengths = listOf(5L, 7L, 0L, 11L)
        partialLengths.forEachIndexed { index, length ->
            controller.chunkFile(stored.fileName, index)?.writeBytes(ByteArray(length.toInt()))
        }

        val snapshot = controller.queryDownload(stored)

        assertEquals(AppUpdateController.DownloadStatus.Running, snapshot.status)
        assertEquals(partialLengths.sum(), snapshot.downloadedBytes)
        assertEquals(sizeBytes, snapshot.totalBytes)
        assertEquals(ranges.size, partialLengths.size)
    }

    @Test
    fun `assembled artifact preserves exact chunk order and removes parts`() {
        val sizeBytes = 100L
        val bytes = ByteArray(sizeBytes.toInt()) { index -> (index * 13 % 251).toByte() }
        val stored = controller.prepareDownload(update(sizeBytes = sizeBytes))
        UpdateDownloadChunks.ranges(sizeBytes).forEachIndexed { index, range ->
            val segment = bytes.copyOfRange(range.start.toInt(), range.endInclusive.toInt() + 1)
            controller.chunkFile(stored.fileName, index)?.writeBytes(segment)
        }

        val assembled = controller.assembleDownload(stored)

        assertNotNull(assembled)
        assertArrayEquals(bytes, assembled?.readBytes())
        assertTrue(
            UpdateDownloadChunks.ranges(sizeBytes).indices.all { index ->
                controller.chunkFile(stored.fileName, index)?.isFile != true
            },
        )
    }

    @Test
    fun `retrying a failed download keeps partial chunks`() {
        val sizeBytes = 100L
        val update = update(sizeBytes = sizeBytes)
        val first = controller.prepareDownload(update)
        controller.chunkFile(first.fileName, 0)?.writeBytes(ByteArray(19))
        controller.noteDownloadFailed(IOException("offline"))

        controller.prepareDownload(update)

        assertEquals(19L, controller.chunkFile(first.fileName, 0)?.length())
        assertEquals(AppUpdateController.DownloadStatus.Pending, controller.storedDownload()?.state)
    }

    @Test
    fun `switching artifacts removes stale chunk files`() {
        val first = controller.prepareDownload(update(fileName = "plexus-vpn-0.4.0-arm64-v8a.apk"))
        controller.chunkFile(first.fileName, 0)?.writeBytes(ByteArray(19))

        controller.prepareDownload(update(fileName = "plexus-vpn-0.4.1-arm64-v8a.apk"))

        assertFalse(controller.chunkFile(first.fileName, 0)?.isFile == true)
    }

    @Test
    fun `unrecoverable legacy platform download state is discarded`() {
        preferences.edit()
            .putLong("download_id", 42L)
            .putString("version", "0.4.0")
            .putInt("version_code", 20)
            .putString("abi", "arm64-v8a")
            .putString("file_name", "plexus-vpn-0.4.0-arm64-v8a.apk")
            .putString("sha256", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
            .putLong("size_bytes", 12_345_678L)
            .putString("download_base_url", "https://api.plexus.ing/downloads")
            .commit()

        assertNull(controller.storedDownload())
        assertFalse(preferences.contains("download_id"))
        assertFalse(preferences.contains("version"))
    }

    @Test
    fun `download state transitions reject stale attempt tokens`() {
        val stored = controller.prepareDownload(update())

        controller.noteDownloadFailed(IOException("offline"), downloadToken = "stale-token")
        assertEquals(AppUpdateController.DownloadStatus.Pending, controller.storedDownload()?.state)
        controller.noteDownloadFailed(IOException("offline"), downloadToken = stored.downloadToken)

        assertEquals(AppUpdateController.DownloadStatus.Failed, controller.storedDownload()?.state)
    }

    @Test
    fun `stored download rejects malformed persisted artifact host`() {
        controller.prepareDownload(update())
        preferences.edit().putString("download_base_url", "https://evil.example/downloads").commit()

        assertNull(controller.storedDownload())
    }

    private fun update(
        fileName: String = "plexus-vpn-0.4.0-arm64-v8a.apk",
        sizeBytes: Long = 12_345_678L,
        downloadBaseUrl: String = "https://api.plexus.ing/downloads",
    ): AppUpdateController.Update = AppUpdateController.Update(
        version = "0.4.0",
        versionCode = 20,
        abi = "arm64-v8a",
        artifact = AppUpdateArtifact(
            fileName = fileName,
            sha256 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            sizeBytes = sizeBytes,
        ),
        downloadBaseUrl = downloadBaseUrl,
    )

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
