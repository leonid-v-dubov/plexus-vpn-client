package ing.plexus.vpn.auth

import org.json.JSONObject
import java.security.MessageDigest
import android.util.Base64

/** Solves ALTCHA proof-of-work challenges the same way the hosted widget does:
 * brute-forces the number whose salted SHA-256 matches the challenge hash, then
 * packs the standard single-use payload. Runs on an IO thread; the server-side
 * difficulty is tuned for interactive web use, so the solve is a sub-second to
 * few-second spin on a phone. */
object AltchaSolver {

    fun solve(challengeJson: String, maxIterations: Int = 2_000_000): String? {
        val parsed = runCatching { JSONObject(challengeJson) }.getOrNull() ?: return null
        val algorithm = parsed.optString("algorithm")
        if (!algorithm.equals("SHA-256", ignoreCase = true)) return null
        val challenge = parsed.optString("challenge")
        val salt = parsed.optString("salt")
        val signature = parsed.optString("signature")
        val maxNumber = parsed.optInt("maxnumber", 1_000_000)
        if (challenge.isBlank() || salt.isBlank()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val limit = minOf(maxNumber, maxIterations)
        for (number in 0..limit) {
            digest.reset()
            val hex = digest.digest((salt + number).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            if (hex == challenge) {
                val payload = JSONObject()
                    .put("algorithm", "SHA-256")
                    .put("challenge", challenge)
                    .put("number", number)
                    .put("salt", salt)
                    .put("signature", signature)
                    .toString()
                return Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            }
        }
        return null
    }
}
