package ing.plexus.vpn.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

data class AppUpdateArtifact(
    val fileName: String,
    val sha256: String,
    val sizeBytes: Long,
)

data class AppUpdateManifest(
    val version: String,
    val versionCode: Int,
    val artifacts: Map<String, AppUpdateArtifact>,
) {
    fun selectArtifact(supportedAbis: List<String>): Pair<String, AppUpdateArtifact>? {
        supportedAbis.forEach { abi ->
            artifacts[abi]?.let { return abi to it }
        }
        return artifacts[UniversalAbi]?.let { UniversalAbi to it }
    }

    companion object {
        const val UniversalAbi = "universal"
    }
}

/** Parser for the direct-distribution update manifest. The file is small and
 * public, but it steers a large binary download, so validation is deliberately
 * strict: no path-bearing file names, exact hex digests and positive sizes. */
object AppUpdateManifestParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val fileNamePattern = Regex("plexus-vpn-[A-Za-z0-9.+-]+-full-[A-Za-z0-9_-]+\\.apk")
    private val sha256Pattern = Regex("[0-9a-fA-F]{64}")

    fun parse(body: String): AppUpdateManifest? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val version = root.string("version")?.takeIf { it.length <= 64 } ?: return null
        val versionCode = root.int("versionCode")?.takeIf { it > 0 } ?: return null
        val artifactsObject = root["artifacts"] as? JsonObject ?: return null
        val artifacts = artifactsObject.entries.associate { (abi, element) ->
            val artifactObject = element as? JsonObject ?: return null
            val fileName = artifactObject.string("file")
                ?.takeIf { fileNamePattern.matches(it) }
                ?: return null
            val sha256 = artifactObject.string("sha256")
                ?.takeIf { sha256Pattern.matches(it) }
                ?.lowercase()
                ?: return null
            val sizeBytes = artifactObject.long("sizeBytes")?.takeIf { it > 0 } ?: return null
            abi to AppUpdateArtifact(fileName, sha256, sizeBytes)
        }
        if (artifacts.isEmpty()) return null
        AppUpdateManifest(version, versionCode, artifacts)
    }.getOrNull()

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(name: String): Int? =
        (this[name] as? JsonPrimitive)?.content?.toIntOrNull()

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.content?.toLongOrNull()
}
