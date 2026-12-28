package ing.plexus.vpn.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import ing.plexus.vpn.core.domain.BypassCatalogV2
import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.QuotaSnapshot
import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.core.domain.TransportProtocol
import ing.plexus.vpn.core.domain.VkturnDeviceState
import ing.plexus.vpn.core.domain.VkturnMetadata
import ing.plexus.vpn.core.domain.VkturnTerminator
import ing.plexus.vpn.core.subscription.SubscriptionStore
import ing.plexus.vpn.core.subscription.VkturnDeviceStore
import ing.plexus.vpn.vkturnharvest.VkTurnCredential
import ing.plexus.vpn.vkturnharvest.VkTurnCredentialStore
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
class EncryptedSubscriptionStore(context: Context) : SubscriptionStore, VkturnDeviceStore, VkTurnCredentialStore {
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
        val ok = prefs.edit()
            .remove(PayloadKey)
            .remove(VkturnPayloadKey)
            .remove(VkturnCredentialPayloadKey)
            .commit()
        if (!ok) throw GeneralSecurityException("subscription store clear failed")
    }

    @Synchronized
    override fun loadVkturnDevice(): VkturnDeviceState? {
        val encoded = prefs.getString(VkturnPayloadKey, null) ?: return null
        return runCatching {
            val plain = decrypt(Base64.decode(encoded, Base64.NO_WRAP))
            vkturnDeviceFromJson(JSONObject(plain.decodeToString()))
        }.getOrElse {
            // Only the corrupt device payload is dropped; the subscription
            // snapshot is an unrelated credential and stays untouched.
            prefs.edit().remove(VkturnPayloadKey).commit()
            null
        }
    }

    @Synchronized
    override fun saveVkturnDevice(state: VkturnDeviceState) {
        val plain = vkturnDeviceToJson(state).toString().encodeToByteArray()
        val encrypted = encrypt(plain)
        val ok = prefs.edit()
            .putString(VkturnPayloadKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        if (!ok) throw GeneralSecurityException("vkturn device store commit failed")
    }

    @Synchronized
    override fun clearVkturnDevice() {
        val ok = prefs.edit().remove(VkturnPayloadKey).commit()
        if (!ok) throw GeneralSecurityException("vkturn device store clear failed")
    }

    @Synchronized
    override fun loadVkturnCredential(): VkTurnCredentialStore.Persisted? {
        val encoded = prefs.getString(VkturnCredentialPayloadKey, null) ?: return null
        return runCatching {
            val plain = decrypt(Base64.decode(encoded, Base64.NO_WRAP))
            persistedFromJson(JSONObject(plain.decodeToString()))
        }.getOrElse {
            // Only the corrupt credential payload is dropped; the subscription
            // snapshot and the device peer are unrelated credential material.
            prefs.edit().remove(VkturnCredentialPayloadKey).commit()
            null
        }
    }

    @Synchronized
    override fun saveVkturnCredentialSuccess(credential: VkTurnCredential) {
        writePersisted(credential, null, null)
    }

    @Synchronized
    override fun saveVkturnCredentialFailure(antiBot: Boolean, atEpochSec: Long) {
        writePersisted(loadVkturnCredential()?.credential, antiBot, atEpochSec)
    }

    @Synchronized
    override fun clearVkturnCredential() {
        val ok = prefs.edit().remove(VkturnCredentialPayloadKey).commit()
        if (!ok) throw GeneralSecurityException("vkturn credential store clear failed")
    }

    private fun writePersisted(credential: VkTurnCredential?, antiBot: Boolean?, failureAt: Long?) {
        val root = JSONObject().apply {
            put("version", 1)
            if (credential != null) {
                put("credential", JSONObject().apply {
                    put("urls", JSONArray().apply { credential.urls.forEach { put(it) } })
                    put("username", credential.username)
                    put("credential", credential.credential)
                    put("expiresAt", credential.expiresAtEpochSec)
                    put("harvestedAt", credential.harvestedAtEpochSec)
                })
            }
            if (antiBot != null && failureAt != null) {
                put("failureAntiBot", antiBot)
                put("failureAt", failureAt)
            }
        }
        val encrypted = encrypt(root.toString().encodeToByteArray())
        val ok = prefs.edit()
            .putString(VkturnCredentialPayloadKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        if (!ok) throw GeneralSecurityException("vkturn credential store commit failed")
    }

    /** The payload was validated before it was ever persisted, but the same
     *  defensive shape rules as the parser apply: anything malformed drops
     *  the whole payload rather than reviving partial credential material. */
    private fun persistedFromJson(root: JSONObject): VkTurnCredentialStore.Persisted? {
        if (root.optInt("version") != 1) return null
        val credentialJson = root.optJSONObject("credential")
        val credential = credentialJson?.let { json ->
            val urls = json.optJSONArray("urls") ?: return null
            val list = (0 until urls.length()).map { urls.optString(it) }
            if (list.isEmpty() || list.any { it.isBlank() }) return null
            val username = json.optString("username")
            val secret = json.optString("credential")
            val expiresAt = json.optLong("expiresAt")
            val harvestedAt = json.optLong("harvestedAt")
            if (username.isBlank() || secret.isBlank() || expiresAt <= 0 || harvestedAt <= 0) return null
            VkTurnCredential(list, username, secret, expiresAt, harvestedAt)
        }
        val failureAt = if (root.has("failureAt")) root.optLong("failureAt") else null
        val antiBot = if (root.has("failureAntiBot")) root.optBoolean("failureAntiBot") else null
        if (credential == null && failureAt == null) return null
        return VkTurnCredentialStore.Persisted(
            credential,
            antiBot,
            failureAt?.takeIf { it > 0 },
        )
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
        snapshot.splitTunnel?.let { split ->
            root.put("splitTunnel", JSONObject().apply {
                put("v", split.version)
                put("mode", when (split.mode) {
                    SplitTunnelMode.Exclude -> "exclude"
                    SplitTunnelMode.Include -> "include"
                })
                put("updated", split.updatedAtEpochMs)
                put("excl", split.excludeDomains
                    ?.let { atoms -> JSONArray().apply { atoms.forEach { put(it) } } }
                    ?: JSONObject.NULL)
                put("incl", split.includeDomains
                    ?.let { atoms -> JSONArray().apply { atoms.forEach { put(it) } } }
                    ?: JSONObject.NULL)
                put("exclapps", JSONArray().apply { split.excludeApps.forEach { put(it) } })
                put("inclapps", JSONArray().apply { split.includeApps.forEach { put(it) } })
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
        snapshot.vkturn?.let { metadata ->
            root.put("vkturn", JSONObject().apply {
                put("v", metadata.version)
                put("streams", metadata.streams)
                put("kid", metadata.kid)
                put("usec", metadata.userSecret)
                put("term", JSONArray().apply {
                    metadata.terminators.forEach { terminator ->
                        put(JSONObject().apply {
                            put("id", terminator.id)
                            put("host", terminator.host)
                            put("port", terminator.port)
                            put("certfp", terminator.certFingerprint)
                        })
                    }
                })
            })
        }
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
                    put("laneLatencyMs", endpoint.laneLatencyMs ?: JSONObject.NULL)
                    put("laneConnectMs", endpoint.laneConnectMs ?: JSONObject.NULL)
                    put("laneDown", endpoint.laneDown)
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
                laneLatencyMs = item.optNullableInt("laneLatencyMs"),
                laneConnectMs = item.optNullableInt("laneConnectMs"),
                laneDown = item.optBoolean("laneDown", false),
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
            splitTunnel = splitTunnelFromJson(root.optJSONObject("splitTunnel")),
            vkturn = vkturnFromJson(root.optJSONObject("vkturn")),
        )
    }

    /** The stored v3 state was validated by the subscription parser before it
     * was persisted. The read still enforces the same inclusion invariant so a
     * corrupt or future payload can never silently turn the tunnel into a
     * pass-through. */
    private fun splitTunnelFromJson(splitJson: JSONObject?): SplitTunnelV3? {
        val json = splitJson ?: return null
        if (json.optInt("v") != 1) return null
        val mode = when (json.optString("mode")) {
            "exclude" -> SplitTunnelMode.Exclude
            "include" -> SplitTunnelMode.Include
            else -> return null
        }
        val updatedAt = json.optLong("updated").takeIf { it > 0L } ?: return null
        if ((json.has("excl") && !json.isNull("excl") && json.optJSONArray("excl") == null) ||
            (json.has("incl") && !json.isNull("incl") && json.optJSONArray("incl") == null)
        ) {
            return null
        }
        val excludeDomains = nullableStringList(json, "excl")
        val includeDomains = nullableStringList(json, "incl")
        val excludeApps = stringList(json.optJSONArray("exclapps"))
        val includeApps = stringList(json.optJSONArray("inclapps"))
        if (mode == SplitTunnelMode.Include && includeDomains.isNullOrEmpty() && includeApps.isEmpty()) {
            return null
        }
        return SplitTunnelV3(
            version = 1,
            mode = mode,
            updatedAtEpochMs = updatedAt,
            excludeDomains = excludeDomains,
            includeDomains = includeDomains,
            excludeApps = excludeApps,
            includeApps = includeApps,
        )
    }

    /** Reads a domain-list cell while preserving its null/empty distinction:
     * absent or JSONObject.NULL means unset, while an empty array is the
     * deliberately cleared list. Present non-array cells are rejected by the
     * caller before this read. */
    private fun nullableStringList(json: JSONObject, name: String): List<String>? {
        if (!json.has(name) || json.isNull(name)) return null
        val array = json.optJSONArray(name) ?: return null
        return stringList(array)
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return List(array.length()) { index -> array.optString(index) }.filter { it.isNotBlank() }
    }

    /** The stored metadata was validated before it was ever persisted and the
     * GCM tag guarantees integrity; the read still degrades to null rather
     * than trusting a payload that violates the contract. */
    private fun vkturnFromJson(vkturnJson: JSONObject?): VkturnMetadata? {
        val json = vkturnJson ?: return null
        if (json.optInt("v") != 2) return null
        val kid = json.optString("kid").takeIf { it.length == 16 } ?: return null
        val usecret = json.optString("usec").takeIf { it.isNotBlank() } ?: return null
        val streams = json.optInt("streams").takeIf { it in 1..8 } ?: return null
        val array = json.optJSONArray("term") ?: return null
        val terminators = List(array.length()) { index ->
            val item = array.optJSONObject(index) ?: return null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return null
            val host = item.optString("host").takeIf { it.isNotBlank() } ?: return null
            val port = item.optInt("port").takeIf { it in 1..65535 } ?: return null
            val certfp = item.optString("certfp").takeIf { it.length == 64 } ?: return null
            VkturnTerminator(id, host, port, certfp)
        }
        if (terminators.isEmpty()) return null
        return VkturnMetadata(version = 2, terminators = terminators, kid = kid, userSecret = usecret, streams = streams)
    }

    private fun vkturnDeviceToJson(state: VkturnDeviceState): JSONObject = JSONObject().apply {
        put("version", 1)
        put("deviceId", state.deviceId)
        put("privateKey", state.privateKey)
        put("publicKey", state.publicKey)
        put("address", state.address)
        put("serverPublicKey", state.serverPublicKey)
        put("jc", state.jc ?: JSONObject.NULL)
        put("jmin", state.jmin ?: JSONObject.NULL)
        put("jmax", state.jmax ?: JSONObject.NULL)
        put("s1", state.s1 ?: JSONObject.NULL)
        put("s2", state.s2 ?: JSONObject.NULL)
        put("h1", state.h1 ?: JSONObject.NULL)
        put("h2", state.h2 ?: JSONObject.NULL)
        put("h3", state.h3 ?: JSONObject.NULL)
        put("h4", state.h4 ?: JSONObject.NULL)
        put("mtu", state.mtu)
        put("persistentKeepalive", state.persistentKeepalive)
        put("subscriptionUrl", state.subscriptionUrl)
        put("mintedAtEpochSeconds", state.mintedAtEpochSeconds)
    }

    private fun vkturnDeviceFromJson(root: JSONObject): VkturnDeviceState {
        if (root.optInt("version") != 1) throw GeneralSecurityException("unsupported store version")
        return VkturnDeviceState(
            deviceId = root.getString("deviceId"),
            privateKey = root.getString("privateKey"),
            publicKey = root.getString("publicKey"),
            address = root.getString("address"),
            serverPublicKey = root.getString("serverPublicKey"),
            jc = root.optNullableInt("jc"),
            jmin = root.optNullableInt("jmin"),
            jmax = root.optNullableInt("jmax"),
            s1 = root.optNullableInt("s1"),
            s2 = root.optNullableInt("s2"),
            h1 = root.optNullableLong("h1"),
            h2 = root.optNullableLong("h2"),
            h3 = root.optNullableLong("h3"),
            h4 = root.optNullableLong("h4"),
            mtu = root.optInt("mtu").takeIf { it > 0 } ?: DefaultMtu,
            persistentKeepalive = if (root.isNull("persistentKeepalive")) {
                DefaultKeepaliveSeconds
            } else {
                root.optInt("persistentKeepalive")
            },
            subscriptionUrl = root.getString("subscriptionUrl"),
            mintedAtEpochSeconds = root.optLong("mintedAtEpochSeconds"),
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
        private const val VkturnPayloadKey = "vkturn_device_v1"
        private const val VkturnCredentialPayloadKey = "vkturn_credential_v1"
        private const val DefaultMtu = 880
        private const val DefaultKeepaliveSeconds = 25
        private const val AndroidKeyStore = "AndroidKeyStore"
        private const val KeyAlias = "plexus_subscription_snapshot"
        private const val AesGcm = "AES/GCM/NoPadding"
        private const val GcmIvBytes = 12
        private const val GcmTagBits = 128
    }
}
