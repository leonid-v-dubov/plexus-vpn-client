package ing.plexus.vpn.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted session-cookie vault. Cookie values are credential material and never
 * touch plaintext preferences, files or logs. */
class EncryptedAuthStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("secure_auth_store", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): Map<String, String> {
        val encoded = prefs.getString(PayloadKey, null) ?: return emptyMap()
        return runCatching {
            val plain = decrypt(Base64.decode(encoded, Base64.NO_WRAP)).decodeToString()
            val root = JSONObject(plain)
            buildMap {
                for (name in listOf("SESSION", "JSESSIONID", "XSRF-TOKEN")) {
                    if (!root.isNull(name)) put(name, root.getString(name))
                }
            }
        }.getOrElse {
            clear()
            emptyMap()
        }
    }

    @Synchronized
    fun save(cookies: Map<String, String>) {
        val root = JSONObject()
        cookies.forEach { (name, value) -> root.put(name, value) }
        val ok = prefs.edit().putString(
            PayloadKey,
            Base64.encodeToString(encrypt(root.toString().encodeToByteArray()), Base64.NO_WRAP),
        ).commit()
        if (!ok) throw SecurityException("auth store commit failed")
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(PayloadKey).commit()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun decrypt(payload: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        return cipher.doFinal(payload.copyOfRange(12, payload.size))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry("plexus_auth_session", null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                "plexus_auth_session",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PayloadKey = "auth_session_v1"
    }
}
