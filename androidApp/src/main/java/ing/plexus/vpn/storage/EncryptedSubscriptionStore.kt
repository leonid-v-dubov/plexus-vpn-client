package ing.plexus.vpn.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import ing.plexus.vpn.core.domain.BypassCatalogV2
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.QuotaSnapshot
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.core.subscription.SubscriptionStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Android platform persistence adapter for subscription state. The complete
 * serialized snapshot is encrypted with an Android Keystore-backed AES-GCM key;
 * the URL, endpoint UUIDs and cached transport parameters never touch plaintext
 * SharedPreferences or files. */
class EncryptedSubscriptionStore(context: Context) : SubscriptionStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    @Synchronized
    override fun load(): SubscriptionSnapshot? {
        val encoded = prefs.getString(PayloadKey, null) ?: return null
        return runCatching {
            val plain = decrypt(Base64.decode(encoded, Base64.NO_WRAP))
            fromJson(JSONObject(plain.decodeToString()))
        }.getOrElse {
            clear()
            null
        }
    }

    @Synchronized
    override fun save(snapshot: SubscriptionSnapshot) {
        val plain = toJson(snapshot).toString().encodeToByteArray()
        val encrypted = encrypt(plain)
        val ok = prefs.edit()
            .putString(PayloadKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        if (!ok) throw GeneralSecurityException("subscription store commit failed")
    }

    @Synchronized
    override fun clear() {
        val ok = prefs.edit().remove(PayloadKey).commit()
        if (!ok) throw GeneralSecurityException("subscription store clear failed")
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AesGcm)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ciphertext = cipher.doFinal(plain)
        return cipher.iv + ciphertext
    }

    private fun decrypt(payload: ByteArray): ByteArray {
        require(payload.size > GcmIvBytes) { "payload too short" }
        val iv = payload.copyOfRange(0, GcmIvBytes)
        val ciphertext = payload.copyOfRange(GcmIvBytes, payload.size)
        val cipher = Cipher.getInstance(AesGcm)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GcmTagBits, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(AndroidKeyStore).apply { load(null) }
        (store.getEntry(KeyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, AndroidKeyStore)
        generator.init(
            KeyGenParameterSpec.Builder(
                KeyAlias,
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

    private fun toJson(snapshot: SubscriptionSnapshot): JSONObject {
        val root = JSONObject()
        root.put("version", 1)
        root.put("subscriptionUrl", snapshot.subscriptionUrl)
        root.putNullable("selectedEndpointId", snapshot.selectedEndpointId)
        root.putNullable("profileTitle", snapshot.profileTitle)
        root.put("fetchedAtEpochSeconds", snapshot.fetchedAtEpochSeconds ?: JSONObject.NULL)
        root.put("updateIntervalHours", snapshot.updateIntervalHours ?: JSONObject.NULL)
        root.put("bypassDomains", JSONArray().apply {
            snapshot.bypassDomains.forEach { put(it) }
        })
        snapshot.bypassV2?.let { v2 ->
            root.put("bypassV2", JSONObject().apply {
                put("countries", JSONObject().apply {
                    v2.countryAtoms.forEach { (country, atoms) ->
                        put(country, JSONArray().apply { atoms.forEach { put(it) } })
                    }
                })
                put("custom", v2.customAtoms
                    ?.let { atoms -> JSONArray().apply { atoms.forEach { put(it) } } }
                    ?: JSONObject.NULL)
            })
        }
        root.put("quota", JSONObject().apply {
            put("usedBytes", snapshot.quota.usedBytes ?: JSONObject.NULL)
            put("totalBytes", snapshot.quota.totalBytes ?: JSONObject.NULL)
            put("expiresAtEpochSeconds", snapshot.quota.expiresAtEpochSeconds ?: JSONObject.NULL)
            put("dailyUsedBytes", snapshot.quota.dailyUsedBytes ?: JSONObject.NULL)
            put("dailyTotalBytes", snapshot.quota.dailyTotalBytes ?: JSONObject.NULL)
            put("dailyResetAtEpochSeconds", snapshot.quota.dailyResetAtEpochSeconds ?: JSONObject.NULL)
        })
        root.put("endpoints", JSONArray().apply {
            snapshot.endpoints.forEach { endpoint ->
                put(JSONObject().apply {
                    put("id", endpoint.id)
                    put("title", endpoint.title)
                    put("protocol", endpoint.protocol.name)
                    put("server", endpoint.server)
                    put("port", endpoint.port)
                    put("uuid", endpoint.uuid)
                    put("security", endpoint.security)
                    put("transport", endpoint.transport)
                    putNullable("sni", endpoint.sni)
                    putNullable("flow", endpoint.flow)
                    putNullable("publicKey", endpoint.publicKey)
                    putNullable("shortId", endpoint.shortId)
                    putNullable("fingerprint", endpoint.fingerprint)
                    putNullable("path", endpoint.path)
                    putNullable("hostHeader", endpoint.hostHeader)
                    putNullable("packetEncoding", endpoint.packetEncoding)
                    put("routeClass", endpoint.routeClass.name)
                    putNullable("routeId", endpoint.routeId)
                    put("routePriority", endpoint.routePriority ?: JSONObject.NULL)
                    putNullable("entryCountry", endpoint.entryCountry)
                })
            }
        })
        return root
    }

    private fun fromJson(root: JSONObject): SubscriptionSnapshot {
        if (root.optInt("version") != 1) throw GeneralSecurityException("unsupported store version")
        val quotaJson = root.optJSONObject("quota") ?: JSONObject()
        val endpoints = mutableListOf<Endpoint>()
        val array = root.optJSONArray("endpoints") ?: JSONArray()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            endpoints += Endpoint(
                id = item.getString("id"),
                title = item.getString("title"),
                protocol = runCatching { TransportProtocol.valueOf(item.getString("protocol")) }
                    .getOrDefault(TransportProtocol.Unsupported),
                server = item.getString("server"),
                port = item.getInt("port"),
                uuid = item.getString("uuid"),
                security = item.getString("security"),
                transport = item.getString("transport"),
                sni = item.optNullableString("sni"),
                flow = item.optNullableString("flow"),
                publicKey = item.optNullableString("publicKey"),
                shortId = item.optNullableString("shortId"),
                fingerprint = item.optNullableString("fingerprint"),
                path = item.optNullableString("path"),
                hostHeader = item.optNullableString("hostHeader"),
                packetEncoding = item.optNullableString("packetEncoding"),
                routeClass = runCatching { EndpointRouteClass.valueOf(item.optString("routeClass")) }
                    .getOrDefault(EndpointRouteClass.Unknown),
                routeId = item.optNullableString("routeId"),
                routePriority = item.optNullableInt("routePriority"),
                entryCountry = item.optNullableString("entryCountry"),
            )
        }
        return SubscriptionSnapshot(
            subscriptionUrl = root.getString("subscriptionUrl"),
            endpoints = endpoints,
            selectedEndpointId = root.optNullableString("selectedEndpointId"),
            profileTitle = root.optNullableString("profileTitle"),
            quota = QuotaSnapshot(
                usedBytes = quotaJson.optNullableLong("usedBytes"),
                totalBytes = quotaJson.optNullableLong("totalBytes"),
                expiresAtEpochSeconds = quotaJson.optNullableLong("expiresAtEpochSeconds"),
                dailyUsedBytes = quotaJson.optNullableLong("dailyUsedBytes"),
                dailyTotalBytes = quotaJson.optNullableLong("dailyTotalBytes"),
                dailyResetAtEpochSeconds = quotaJson.optNullableLong("dailyResetAtEpochSeconds"),
            ),
            fetchedAtEpochSeconds = root.optNullableLong("fetchedAtEpochSeconds"),
            updateIntervalHours = if (root.isNull("updateIntervalHours")) null else root.optInt("updateIntervalHours"),
            bypassDomains = root.optJSONArray("bypassDomains")?.let { array ->
                List(array.length()) { index -> array.optString(index) }.filter { it.isNotBlank() }
            }.orEmpty(),
            bypassV2 = root.optJSONObject("bypassV2")?.let { v2Json ->
                val countries = linkedMapOf<String, List<String>>()
                v2Json.optJSONObject("countries")?.let { countriesJson ->
                    for (key in countriesJson.keys()) {
                        countriesJson.optJSONArray(key)?.let { array ->
                            countries[key] = List(array.length()) { index -> array.optString(index) }
                                .filter { it.isNotBlank() }
                        }
                    }
                }
                BypassCatalogV2(
                    countryAtoms = countries,
                    customAtoms = if (!v2Json.has("custom") || v2Json.isNull("custom")) {
                        null
                    } else {
                        v2Json.optJSONArray("custom")?.let { array ->
                            List(array.length()) { index -> array.optString(index) }.filter { it.isNotBlank() }
                        }
                    },
                )
            },
        )
    }

    private fun JSONObject.putNullable(name: String, value: String?) {
        put(name, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optNullableString(name: String): String? =
        if (isNull(name) || !has(name)) null else optString(name).ifBlank { null }

    private fun JSONObject.optNullableLong(name: String): Long? =
        if (isNull(name) || !has(name)) null else optLong(name)

    private fun JSONObject.optNullableInt(name: String): Int? =
        if (isNull(name) || !has(name)) null else optInt(name)

    companion object {
        private const val PreferencesName = "secure_subscription_store"
        private const val PayloadKey = "subscription_snapshot_v1"
        private const val AndroidKeyStore = "AndroidKeyStore"
        private const val KeyAlias = "plexus_subscription_snapshot"
        private const val AesGcm = "AES/GCM/NoPadding"
        private const val GcmIvBytes = 12
        private const val GcmTagBits = 128
    }
}
