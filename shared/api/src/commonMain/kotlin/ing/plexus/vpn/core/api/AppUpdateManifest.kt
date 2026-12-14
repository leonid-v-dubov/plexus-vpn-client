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

/** Detached-signature envelope carried inside the manifest document. The
 *  signature is detached in the cryptographic sense — it signs a canonical
 *  rendering of the validated content fields, never the raw JSON bytes — but
 *  embedded in the same file so publication stays atomic: one immutable
 *  document either verifies as a whole or is worthless. */
data class AppUpdateManifestSignature(
    val alg: String,
    val kid: String,
    val value: String,
)

data class AppUpdateManifest(
    val version: String,
    val versionCode: Int,
    val artifacts: Map<String, AppUpdateArtifact>,
    val signature: AppUpdateManifestSignature? = null,
) {
    fun selectArtifact(supportedAbis: List<String>): Pair<String, AppUpdateArtifact>? {
        supportedAbis.forEach { abi ->
            artifacts[abi]?.let { return abi to it }
        }
        return artifacts[UniversalAbi]?.let { UniversalAbi to it }
    }

    companion object {
        const val UniversalAbi = "universal"

        /** The canonical byte contract the update signature covers. Built
         *  exclusively from validated, normalized model values — never from
         *  raw JSON — so key ordering, whitespace and optional unknown fields
         *  of the wire document cannot affect it, and a stripped or reordered
         *  document verifies only when every content byte matches the signed
         *  intent. Newlines are deterministic and abi keys sort ordinal. */
        fun canonicalSignedContent(manifest: AppUpdateManifest): String {
            val lines = mutableListOf(
                "plexus-vpn-update-manifest/v1",
                manifest.version,
                manifest.versionCode.toString(),
            )
            manifest.artifacts.keys.sorted().forEach { abi ->
                val artifact = manifest.artifacts.getValue(abi)
                lines.add(
                    listOf(abi, artifact.fileName, artifact.sha256.lowercase(), artifact.sizeBytes.toString())
                        .joinToString("|"),
                )
            }
            return lines.joinToString("\n", postfix = "\n")
        }
    }
}

/** Parser for the direct-distribution update manifest. The file is small and
 * public, but it steers a large binary download, so validation is deliberately
 * strict: no path-bearing file names, exact hex digests and positive sizes. */
object AppUpdateManifestParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val fileNamePattern = Regex("(?:plexus|muwaan)-vpn-[A-Za-z0-9.+-]+-full-[A-Za-z0-9_-]+\\.apk")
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
        val signature = parseSignature(root)
        AppUpdateManifest(version, versionCode, artifacts, signature)
    }.getOrNull()

    private val kidPattern = Regex("[0-9a-fA-F]{16}")
    private val signatureValuePattern = Regex("[A-Za-z0-9+/=]{64,200}")

    /** The signature object is optional at parse time — enforcement lives in
     *  the update controller — but when present it must be exactly shaped:
     *  a malformed signature block invalidates the whole document, because a
     *  host stripped down to a broken signature is indistinguishable from an
     *  attack and must never silently degrade to unsigned acceptance. */
    private fun parseSignature(root: JsonObject): AppUpdateManifestSignature? {
        val signatureObject = root["signature"] as? JsonObject ?: return null
        val alg = signatureObject.string("alg")
            ?.takeIf { it == SignatureAlgorithm }
            ?: throw IllegalArgumentException("unknown update signature algorithm")
        val kid = signatureObject.string("kid")
            ?.takeIf { kidPattern.matches(it) }?.lowercase()
            ?: throw IllegalArgumentException("malformed update signature key id")
        val value = signatureObject.string("value")
            ?.takeIf { signatureValuePattern.matches(it) }
            ?: throw IllegalArgumentException("malformed update signature value")
        return AppUpdateManifestSignature(alg, kid, value)
    }

    const val SignatureAlgorithm = "ECDSA_P256_SHA256"

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(name: String): Int? =
        (this[name] as? JsonPrimitive)?.content?.toIntOrNull()

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.content?.toLongOrNull()
}
