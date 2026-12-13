package ing.plexus.vpn.update

import ing.plexus.vpn.core.api.AppUpdateManifest
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Verifies the update manifest's embedded detached signature against the
 *  pinned first-party signing keys. The trust model deliberately stops relying
 *  on TLS plus artifact hashing alone: a compromised download host or a CA-path
 *  attacker could otherwise steer clients onto attacker-built APKs that still
 *  match the published sha256, because the attacker writes both. The signing
 *  private key never leaves the owner's offline key custody — the host only
 *  ever serves documents signed elsewhere.
 *
 *  Verification covers the canonical rendering of the validated content
 *  fields ([AppUpdateManifest.canonicalSignedContent]), so every byte that
 *  steers the install — version, versionCode and the per-abi file/hash/size
 *  triples — is exactly what the owner signed; stripped optional fields,
 *  reordered keys and reformatting cannot weaken it. Unknown key ids fail
 *  closed like any other invalid signature: key rotation distributes new
 *  trust anchors inside already-signed app updates. */
object AppUpdateSignatureVerifier {

    /** Pinned trust anchors by key id (first 8 bytes of the SHA-256 over the
     *  DER SubjectPublicKeyInfo, hex). Rotation adds a key here in a client
     *  release that is itself still signed by the retiring key, so the chain
     *  of trust carries forward; retiring removes it once the fleet moved. */
    private val trustedKeys: Map<String, String> = mapOf(
        "200d5db5c4c2658d" to
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEKRuTUOTYppeqioZDTcAlCfYrvUeNN1jx" +
            "siVFMBakWcA7ZkPqPYVi/DxCeOrPrIxGYUqE0rLFHwRUkjPn+VJxbg==",
    )

    fun verify(
        manifest: AppUpdateManifest,
        keys: Map<String, String> = trustedKeys,
    ): Boolean {
        val signature = manifest.signature ?: return false
        val publicKeyBase64 = keys[signature.kid] ?: return false
        return runCatching {
            val keyFactory = KeyFactory.getInstance("EC")
            val publicKey = keyFactory.generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)),
            )
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(
                AppUpdateManifest.canonicalSignedContent(manifest).toByteArray(Charsets.UTF_8),
            )
            verifier.verify(Base64.getDecoder().decode(signature.value))
        }.getOrDefault(false)
    }
}
