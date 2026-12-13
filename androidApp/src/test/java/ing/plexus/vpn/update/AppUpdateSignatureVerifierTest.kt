package ing.plexus.vpn.update

import ing.plexus.vpn.core.api.AppUpdateArtifact
import ing.plexus.vpn.core.api.AppUpdateManifest
import ing.plexus.vpn.core.api.AppUpdateManifestSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cross-implementation proof for the update-signature contract: the fixture
 *  below was signed by the python owner-side signer (scripts/sign_update_manifest.py)
 *  with a dedicated throwaway test key, so a green verification here demonstrates
 *  byte-identical canonicalization across the two implementations — not just
 *  self-consistency. The test private key lives only in test sources and never
 *  signs a production manifest. */
class AppUpdateSignatureVerifierTest {

    private val testKid = "9d72e119d7d48bd0"
    private val testKeys = mapOf(
        testKid to "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE+TPfdl8TLP+/UYMR8nvMl78wYGbiRg4BI6OS858EgQtEGkuQOa0nIT5aQsDCpaYmtaqZUQ/rDnSeOUV53/rklg==",
    )

    private fun fixtureManifest(
        version: String = "0.4.0",
        versionCode: Int = 40,
        armSha256: String = "a".repeat(64),
        signature: AppUpdateManifestSignature? = AppUpdateManifestSignature(
            alg = "ECDSA_P256_SHA256",
            kid = testKid,
            value = "MEYCIQDk5ztIQ1CUUBBFFA3Y015K/1/BrqehM45PgXQ4A1vxRwIhAO+auwGvymTvP6+95Bz026TCoBJh7tuZaIY3Rvzow1eb",
        ),
    ) = AppUpdateManifest(
        version = version,
        versionCode = versionCode,
        artifacts = mapOf(
            "arm64-v8a" to AppUpdateArtifact("plexus-vpn-0.4.0-full-arm64-v8a.apk", armSha256, 44_000_001L),
            "x86_64" to AppUpdateArtifact("plexus-vpn-0.4.0-full-x86_64.apk", "b".repeat(64), 46_000_002L),
        ),
        signature = signature,
    )

    @Test
    fun `python-signed fixture verifies`() {
        assertTrue(AppUpdateSignatureVerifier.verify(fixtureManifest(), testKeys))
    }

    @Test
    fun `canonical content matches the python signer byte for byte`() {
        assertEquals(
            "plexus-vpn-update-manifest/v1\n" +
                "0.4.0\n" +
                "40\n" +
                "arm64-v8a|plexus-vpn-0.4.0-full-arm64-v8a.apk|${"a".repeat(64)}|44000001\n" +
                "x86_64|plexus-vpn-0.4.0-full-x86_64.apk|${"b".repeat(64)}|46000002\n",
            AppUpdateManifest.canonicalSignedContent(fixtureManifest()),
        )
    }

    @Test
    fun `missing signature is refused`() {
        assertFalse(AppUpdateSignatureVerifier.verify(fixtureManifest(signature = null), testKeys))
    }

    @Test
    fun `tampered version is refused`() {
        assertFalse(AppUpdateSignatureVerifier.verify(fixtureManifest(version = "9.9.9"), testKeys))
    }

    @Test
    fun `tampered versionCode is refused`() {
        assertFalse(AppUpdateSignatureVerifier.verify(fixtureManifest(versionCode = 41), testKeys))
    }

    @Test
    fun `tampered artifact hash is refused`() {
        assertFalse(AppUpdateSignatureVerifier.verify(fixtureManifest(armSha256 = "c".repeat(64)), testKeys))
    }

    @Test
    fun `unknown key id is refused`() {
        val foreign = fixtureManifest(
            signature = AppUpdateManifestSignature("ECDSA_P256_SHA256", "0000000000000000",
                fixtureManifest().signature!!.value),
        )
        assertFalse(AppUpdateSignatureVerifier.verify(foreign, testKeys))
    }

    @Test
    fun `uppercase artifact hashes normalize into the canonical form`() {
        // the python fixture lowercased the x86 hash before signing; the kotlin
        // model stores the parser-normalized lowercase form, so verification of
        // an uppercase input must canonicalize identically — proven implicitly
        // by the positive fixture, asserted explicitly here
        val upper = fixtureManifest().copy(
            artifacts = fixtureManifest().artifacts.mapValues { (_, artifact) ->
                artifact.copy(sha256 = artifact.sha256.uppercase())
            },
        )
        assertTrue(AppUpdateSignatureVerifier.verify(upper, testKeys))
    }
}
