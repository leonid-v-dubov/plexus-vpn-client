package ing.plexus.vpn.core.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppUpdateManifestParserTest {
    @Test
    fun parsesValidManifest() {
        val manifest = AppUpdateManifestParser.parse(validManifest)

        assertNotNull(manifest)
        assertEquals("0.3.1", manifest.version)
        assertEquals(5, manifest.versionCode)
        assertEquals(4, manifest.artifacts.size)
        assertEquals(46_045_584, manifest.artifacts.getValue("arm64-v8a").sizeBytes)
    }

    @Test
    fun acceptsMuwaanPrefixedArtifactNames() {
        val body = validManifest.replace(
            "plexus-vpn-0.3.1-full-arm64-v8a.apk",
            "muwaan-vpn-0.4.0-full-arm64-v8a.apk",
        )

        val manifest = AppUpdateManifestParser.parse(body)

        assertNotNull(manifest)
        assertEquals("muwaan-vpn-0.4.0-full-arm64-v8a.apk", manifest.artifacts.getValue("arm64-v8a").fileName)
    }

    @Test
    fun selectsFirstSupportedAbiBeforeUniversalFallback() {
        val manifest = AppUpdateManifestParser.parse(validManifest)!!

        val selected = manifest.selectArtifact(listOf("arm64-v8a", "armeabi-v7a"))

        assertEquals("arm64-v8a", selected?.first)
    }

    @Test
    fun selectsLessPreferredSupportedAbiWhenBetterArtifactIsMissing() {
        val manifest = AppUpdateManifestParser.parse(validManifest)!!
            .copy(artifacts = AppUpdateManifestParser.parse(validManifest)!!.artifacts - "arm64-v8a")

        val selected = manifest.selectArtifact(listOf("arm64-v8a", "armeabi-v7a"))

        assertEquals("armeabi-v7a", selected?.first)
    }

    @Test
    fun fallsBackToUniversalForUnknownAbi() {
        val manifest = AppUpdateManifestParser.parse(validManifest)!!

        val selected = manifest.selectArtifact(listOf("riscv64"))

        assertEquals("universal", selected?.first)
    }

    @Test
    fun rejectsPathBearingArtifactNames() {
        val body = validManifest.replace(
            "plexus-vpn-0.3.1-full-arm64-v8a.apk",
            "../plexus-vpn-0.3.1-full-arm64-v8a.apk",
        )

        assertNull(AppUpdateManifestParser.parse(body))
    }

    @Test
    fun rejectsInvalidSha256() {
        val body = validManifest.replace("c75a9537", "x75a9537")

        assertNull(AppUpdateManifestParser.parse(body))
    }

    @Test
    fun rejectsMissingArtifacts() {
        val body = """{"version":"0.3.1","versionCode":5,"artifacts":{}}"""

        assertNull(AppUpdateManifestParser.parse(body))
    }

    @Test
    fun absentSignatureBlockLeavesSignatureNull() {
        val manifest = AppUpdateManifestParser.parse(validManifest)

        assertNotNull(manifest)
        assertNull(manifest.signature)
    }

    @Test
    fun parsesWellShapedSignatureBlock() {
        val manifest = AppUpdateManifestParser.parse(
            signedManifest("""{"alg":"ECDSA_P256_SHA256","kid":"200D5DB5C4C2658D","value":"$validSignatureValue"}"""),
        )

        assertNotNull(manifest)
        val signature = manifest.signature
        assertNotNull(signature)
        assertEquals("ECDSA_P256_SHA256", signature.alg)
        // key ids normalize to lowercase so verification lookup is case-insensitive
        assertEquals("200d5db5c4c2658d", signature.kid)
        assertEquals(validSignatureValue, signature.value)
    }

    @Test
    fun unknownSignatureAlgorithmInvalidatesTheWholeDocument() {
        val body = signedManifest("""{"alg":"RSA","kid":"200d5db5c4c2658d","value":"$validSignatureValue"}""")

        // a host serving a broken signature is indistinguishable from a
        // stripped-down attack — the document must not degrade to unsigned
        assertNull(AppUpdateManifestParser.parse(body))
    }

    @Test
    fun malformedKeyIdInvalidatesTheWholeDocument() {
        val body = signedManifest("""{"alg":"ECDSA_P256_SHA256","kid":"xyz","value":"$validSignatureValue"}""")

        assertNull(AppUpdateManifestParser.parse(body))
    }

    @Test
    fun malformedSignatureValueInvalidatesTheWholeDocument() {
        val body = signedManifest("""{"alg":"ECDSA_P256_SHA256","kid":"200d5db5c4c2658d","value":"not!base64!"}""")

        assertNull(AppUpdateManifestParser.parse(body))
    }

    private fun signedManifest(signatureJson: String): String =
        validManifest.replace(
            """"versionCode": 5""",
            """"versionCode": 5, "signature": $signatureJson""",
        )

    private val validSignatureValue =
        "MEYCIQDk5ztIQ1CUUBBFFA3Y015K/1/BrqehM45PgXQ4A1vxRwIhAO+auwGvymTvP6+95Bz026TCoBJh7tuZaIY3Rvzow1eb"

    private val validManifest = """
        {
          "version": "0.3.1",
          "versionCode": 5,
          "publishedAt": "2026-12-06",
          "artifacts": {
            "arm64-v8a": {
              "file": "plexus-vpn-0.3.1-full-arm64-v8a.apk",
              "sha256": "c75a95375120276ae148f01f99f437e654bdb8ea819e587e317e0925ad9c733e",
              "sizeBytes": 46045584
            },
            "armeabi-v7a": {
              "file": "plexus-vpn-0.3.1-full-armeabi-v7a.apk",
              "sha256": "57578f4dc6987f446b69090a1a6f95278bb71262e2eea5d097f16f1a8c5a0d7c",
              "sizeBytes": 45321584
            },
            "x86_64": {
              "file": "plexus-vpn-0.3.1-full-x86_64.apk",
              "sha256": "247dca459a1181a5cd29f2a8374a81404ad9570ff66980127ba7f8d08760d9c9",
              "sizeBytes": 48422794
            },
            "universal": {
              "file": "plexus-vpn-0.3.1-full-universal.apk",
              "sha256": "20435fd60960b93a41a61da271aceb14a6385fa52e21acf5c190fbd47bea9027",
              "sizeBytes": 150004063
            }
          }
        }
    """.trimIndent()
}
