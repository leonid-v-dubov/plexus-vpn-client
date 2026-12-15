package ing.plexus.vpn.auth

import ing.plexus.vpn.core.domain.SplitTunnelMode
import ing.plexus.vpn.core.domain.SplitTunnelV3
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class MultipartRequestBody(val bytes: ByteArray, val contentType: String)

data class FeedbackImagePart(val name: String, val mime: String, val bytes: ByteArray)

/** Multipart body for the core's VPN feedback row. The diagnostics attachment is
 * present only after an explicit user opt-in in the feedback form. */
internal fun feedbackMultipartBody(
    text: String,
    diagnostics: ByteArray?,
    images: List<FeedbackImagePart> = emptyList(),
    boundary: String = "----PlexusVpnFeedback" + UUID.randomUUID().toString(),
): MultipartRequestBody {
    val output = ByteArrayOutputStream()
    fun ascii(value: String) {
        output.write(value.toByteArray(Charsets.US_ASCII))
    }
    ascii("--" + boundary + "\r\n")
    ascii("Content-Disposition: form-data; name=\"text\"\r\n\r\n")
    output.write(text.encodeToByteArray())
    ascii("\r\n")
    if (diagnostics != null) {
        ascii("--" + boundary + "\r\n")
        ascii("Content-Disposition: form-data; name=\"diagnostics\"; filename=\"plexus-vpn-diagnostics.txt\"\r\n")
        ascii("Content-Type: text/plain\r\n\r\n")
        output.write(diagnostics)
        ascii("\r\n")
    }
    images.forEachIndexed { index, image ->
        val filename = image.name.replace('\\', '_').replace('"', '_').replace(Regex("[\\r\\n]"), "_").ifBlank { "screenshot-" + (index + 1) }
        ascii("--" + boundary + "\r\n")
        ascii("Content-Disposition: form-data; name=\"files\"; filename=\"" + filename + "\"\r\n")
        ascii("Content-Type: " + image.mime + "\r\n\r\n")
        output.write(image.bytes)
        ascii("\r\n")
    }
    ascii("--" + boundary + "--\r\n")
    return MultipartRequestBody(
        bytes = output.toByteArray(),
        contentType = "multipart/form-data; boundary=" + boundary,
    )
}

/** Small client for the machine-API host family (api.plexus.ing): sign-in,
 * provisioning and user-initiated feedback rows live there so the vpn.* web host can ride the Cloudflare proxy.
 * Uses platform TLS validation and never follows redirects: login responses must
 * not be replayed to a redirect-chosen host. The edge rewrites the bare product
 * namespaces onto the backend rows: /auth/... is central auth, /vpn/... the core's
 * client API. */
class VpnAuthClient(private val store: EncryptedAuthStore) {
    sealed interface ProvisionResult {
        data class Success(val subscriptionUrl: String) : ProvisionResult
        data object Unauthorized : ProvisionResult
        data object Failed : ProvisionResult
    }

    sealed interface RegisterResult {
        data object Success : RegisterResult
        data object PasswordPolicy : RegisterResult
        data object Failed : RegisterResult
    }

    data class VpnConfig(val id: Long, val proto: String, val label: String, val bypassDomains: String?)

    /** Account split-tunnel state as exposed by the owner API. Domain nulls
     * preserve the unset/catalog distinction; app lists have no such
     * distinction and therefore always materialize as lists. */
    data class SplitTunnelAccountState(
        val mode: SplitTunnelMode,
        val excludeDomains: List<String>?,
        val includeDomains: List<String>?,
        val excludeApps: List<String>,
        val includeApps: List<String>,
        val syncEnabled: Boolean,
        val updatedAtEpochMs: Long,
        /** Effective per-entity contour modes. Null only when the server
         * predates the additive contract; clients then fall back to [mode]. */
        val appMode: SplitTunnelMode? = null,
        val domainMode: SplitTunnelMode? = null,
    ) {
        fun asV3(): SplitTunnelV3 = SplitTunnelV3(
            version = 1,
            mode = mode,
            updatedAtEpochMs = updatedAtEpochMs,
            excludeDomains = excludeDomains,
            includeDomains = includeDomains,
            excludeApps = excludeApps,
            includeApps = includeApps,
            appMode = appMode,
            domainMode = domainMode,
        )
    }

    sealed interface FeedbackResult {
        data object Success : FeedbackResult
        data object RateLimited : FeedbackResult
        data object Unauthorized : FeedbackResult
        data object Failed : FeedbackResult
    }

    sealed interface AvailabilityUploadResult {
        data object Success : AvailabilityUploadResult
        data object RateLimited : AvailabilityUploadResult
        data object Unauthorized : AvailabilityUploadResult

        /** No response at all — connect/TLS/timeout failure. This is the only
         *  outcome that can mean network-level blocking of our host; HTTP
         *  errors prove the server was reached and must never count as such. */
        data object Unreachable : AvailabilityUploadResult

        /** The server answered with an error — reached, so not blocking
         *  evidence, but the batch stays queued for a later retry. */
        data object Rejected : AvailabilityUploadResult
    }

    private data class HttpResponse(val code: Int, val body: String?)

    private val hosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
    private val patchHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    @Volatile private var hostIndex = 0
    @Volatile private var cookies = store.load()
    @Volatile private var bearer: String? = store.loadBearer()

    /** Signed-in means either a live session cookie or the long-lived bearer token.
     * Sessions are capped server-side regardless of activity, so the bearer is the
     * continuity anchor: once minted it slides with use and only dies with explicit
     * sign-out or account disable/deletion. */
    val signedIn: Boolean get() = bearer != null || cookies.containsKey("SESSION") || cookies.containsKey("JSESSIONID")

    fun googleClientId(): String? {
        val json = request("GET", "/auth/providers", null, csrf = false) ?: return null
        return runCatching { JSONObject(json).optString("googleClientId").ifBlank { null } }.getOrNull()
    }

    fun login(email: String, password: String): Boolean {
        csrf()
        val body = JSONObject().put("email", email).put("password", password).toString()
        if (request("POST", "/auth/login", body, csrf = true) == null) return false
        mintBearer()
        return true
    }

    fun google(idToken: String): Boolean {
        csrf()
        val body = JSONObject().put("idToken", idToken).toString()
        if (request("POST", "/auth/google", body, csrf = true) == null) return false
        mintBearer()
        return true
    }

    /** Mints the long-lived bearer token from the live session and persists it in the
     * encrypted store. Failure is non-fatal: the session cookie still authenticates
     * until its server-side cap, and the next provisioning pass retries the mint. */
    private fun mintBearer() {
        csrf()
        val body = request("POST", "/auth/token", "{\"label\":\"plexus-vpn-android\"}", csrf = true) ?: return
        val token = runCatching {
            JSONObject(body).optString("token").ifBlank { null }
        }.getOrNull() ?: return
        bearer = token
        store.saveBearer(token)
    }

    /** Existing installs predate the bearer flow: a live session cookie without a
     * stored token gets one lazily, so updating the app never strands the user at
     * the sign-in screen when the session cap arrives. */
    fun ensureBearer() {
        if (bearer == null && (cookies.containsKey("SESSION") || cookies.containsKey("JSESSIONID"))) {
            mintBearer()
        }
    }

    fun provision(): ProvisionResult {
        ensureBearer()
        csrf()
        val response = requestDetailed("POST", "/vpn/provision", "{\"aup\":true}", csrf = true)
            ?: return ProvisionResult.Failed
        if (response.code in 200..299 && response.body != null) {
            val url = runCatching {
                JSONObject(response.body).optString("subscriptionUrl").ifBlank { null }
            }.getOrNull()
            return if (url == null) ProvisionResult.Failed else ProvisionResult.Success(url)
        }
        if ((response.code == 401 || response.code == 403) && sessionDefinitelyInvalid()) {
            clear()
            return ProvisionResult.Unauthorized
        }
        return ProvisionResult.Failed
    }


    /** Owner-visible VPN peers. Used by the Android bypass editor; credentials never
     * leave the account API and only ids/labels/rules enter UI state. */
    fun vpnConfigs(): List<VpnConfig>? {
        ensureBearer()
        val body = request("GET", "/vpn/configs", null, csrf = false) ?: return null
        return runCatching {
            val array = JSONArray(body)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(VpnConfig(
                        id = item.getLong("id"),
                        proto = item.optString("proto"),
                        label = item.optString("label"),
                        bypassDomains = item.optString("bypassDomains").ifBlank { null },
                    ))
                }
            }
        }.getOrNull()
    }

    /** Saves the server-owned manual bypass list. Empty input deliberately clears it;
     * normalization and validation stay server-side. */
    fun updateBypass(id: Long, domains: String): Boolean {
        ensureBearer()
        csrf()
        val body = JSONObject().put("bypassDomains", domains).toString()
        val response = requestDetailed("PATCH", "/vpn/configs/$id", body, csrf = true) ?: return false
        return response.code in 200..299
    }

    /** Reads the account-owned split tunneling state. Null means transport or
     * authentication trouble rather than the implicit default: callers must not
     * overwrite local state on an ambiguous read. */
    fun splitTunnel(): SplitTunnelAccountState? {
        ensureBearer()
        val body = request("GET", "/vpn/split-tunnel", null, csrf = false) ?: return null
        return parseSplitTunnelState(body)
    }

    /** Whole-state account write. The server owns the resulting updatedAt
     * timestamp, so callers must persist the returned revision rather than
     * assuming their local edit time won the last-write-wins comparison. */
    fun writeSplitTunnel(state: SplitTunnelV3, syncEnabled: Boolean): SplitTunnelAccountState? {
        ensureBearer()
        csrf()
        val body = JSONObject()
            .put("mode", state.mode.name.lowercase())
            .put("excludeDomains", state.excludeDomains?.joinToString(",") ?: JSONObject.NULL)
            .put("includeDomains", state.includeDomains?.joinToString(",") ?: JSONObject.NULL)
            .put("excludeApps", state.excludeApps.joinToString(","))
            .put("includeApps", state.includeApps.joinToString(","))
            .put("syncEnabled", syncEnabled)
            .put("appMode", state.effectiveAppMode.name.lowercase())
            .put("domainMode", state.effectiveDomainMode.name.lowercase())
            .toString()
        val response = requestDetailed("PUT", "/vpn/split-tunnel", body, csrf = true) ?: return null
        return response.body?.let(::parseSplitTunnelState)
    }

    private fun parseSplitTunnelState(body: String): SplitTunnelAccountState? = runCatching {
        val json = JSONObject(body)
        val mode = when (json.optString("mode")) {
            "exclude" -> SplitTunnelMode.Exclude
            "include" -> SplitTunnelMode.Include
            else -> return null
        }
        SplitTunnelAccountState(
            mode = mode,
            excludeDomains = splitTunnelDomainList(json, "excludeDomains"),
            includeDomains = splitTunnelDomainList(json, "includeDomains"),
            excludeApps = splitTunnelAppList(json, "excludeApps"),
            includeApps = splitTunnelAppList(json, "includeApps"),
            syncEnabled = json.optBoolean("syncEnabled", false),
            updatedAtEpochMs = json.optLong("updatedAt", 0L),
            appMode = splitTunnelEntityMode(json, "appMode"),
            domainMode = splitTunnelEntityMode(json, "domainMode"),
        )
    }.getOrNull()

    private fun splitTunnelEntityMode(json: JSONObject, key: String): SplitTunnelMode? =
        when (json.optString(key)) {
            "exclude" -> SplitTunnelMode.Exclude
            "include" -> SplitTunnelMode.Include
            else -> null
        }

    private fun splitTunnelDomainList(json: JSONObject, key: String): List<String>? {
        if (!json.has(key) || json.isNull(key)) return null
        return json.optString(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun splitTunnelAppList(json: JSONObject, key: String): List<String> {
        if (!json.has(key) || json.isNull(key)) return emptyList()
        return json.optString(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** Sends user-initiated feedback through the VPN-namespaced core row. The
     * diagnostics bytes are already sanitized by DiagnosticLog; this method only
     * transports them and never logs their content. */
    fun submitFeedback(text: String, diagnostics: ByteArray?, images: List<FeedbackImagePart> = emptyList()): FeedbackResult {
        ensureBearer()
        csrf()
        val payload = feedbackMultipartBody(text, diagnostics, images)
        val response = requestDetailed("POST", "/vpn/feedback", payload.bytes, payload.contentType, csrf = true)
            ?: return FeedbackResult.Failed
        if (response.code in 200..299) return FeedbackResult.Success
        if (response.code == 429) return FeedbackResult.RateLimited
        if ((response.code == 401 || response.code == 403) && sessionDefinitelyInvalid()) {
            clear()
            return FeedbackResult.Unauthorized
        }
        return FeedbackResult.Failed
    }

    /** Opt-in availability report batch. The payload is pre-built coarse JSON —
     * this method transports it verbatim and never inspects or logs the content,
     * exactly like the feedback diagnostics attachment. */
    fun uploadAvailabilityReports(payload: String): AvailabilityUploadResult {
        ensureBearer()
        csrf()
        val response = requestDetailed("POST", "/vpn/availability-reports", payload, csrf = true)
            ?: return AvailabilityUploadResult.Unreachable
        if (response.code in 200..299) return AvailabilityUploadResult.Success
        if (response.code == 429) return AvailabilityUploadResult.RateLimited
        if ((response.code == 401 || response.code == 403) && sessionDefinitelyInvalid()) {
            clear()
            return AvailabilityUploadResult.Unauthorized
        }
        return AvailabilityUploadResult.Rejected
    }

    fun altchaChallenge(): String? {
        return request("GET", "/altcha/challenge", null, csrf = false)
    }

    /** Registers a new central account. The server answers 202 uniformly to avoid
     * account enumeration, so success only means the verification email is on its
     * way — the user still confirms the address before the first sign-in. A 400 is
     * the correctable password-policy rejection the server deliberately runs before
     * burning the single-use proof. */
    fun register(email: String, password: String, name: String, handle: String, altchaPayload: String): RegisterResult {
        csrf()
        val body = JSONObject()
            .put("email", email)
            .put("password", password)
            .put("name", name)
            .put("handle", handle)
            .put("altcha", altchaPayload)
            .toString()
        val response = requestDetailed("POST", "/auth/registration", body, csrf = true)
            ?: return RegisterResult.Failed
        return when {
            response.code in 200..299 -> RegisterResult.Success
            response.code == 400 -> RegisterResult.PasswordPolicy
            else -> RegisterResult.Failed
        }
    }

    fun logout() {
        csrf()
        request("POST", "/auth/logout", "{}", csrf = true)
        clear()
    }

    fun clear() {
        cookies = emptyMap()
        bearer = null
        store.clear()
    }

    private fun csrf() {
        request("GET", "/auth/csrf", null, csrf = false)
    }

    private fun request(method: String, path: String, body: String?, csrf: Boolean): String? =
        requestDetailed(method, path, body, csrf)
            ?.takeIf { it.code in 200..299 }
            ?.body

    private fun requestDetailed(method: String, path: String, body: String?, csrf: Boolean): HttpResponse? =
        requestDetailed(method, path, body?.encodeToByteArray(), "application/json", csrf)

    private fun requestDetailed(
        method: String,
        path: String,
        body: ByteArray?,
        contentType: String,
        csrf: Boolean,
    ): HttpResponse? {
        val start = hostIndex
        repeat(hosts.size) { offset ->
            val index = (start + offset) % hosts.size
            try {
                val result = perform(hosts[index] + path, method, body, contentType, csrf)
                hostIndex = index
                return result
            } catch (_: IOException) {
                // try the mirror entry once
            }
        }
        return null
    }

    private fun sessionDefinitelyInvalid(): Boolean {
        if (!signedIn) return true
        val response = requestDetailed("GET", "/me", null, csrf = false) ?: return false
        return response.code == 401 || response.code == 403
    }

    private fun perform(
        base: String,
        method: String,
        body: ByteArray?,
        contentType: String,
        csrf: Boolean,
    ): HttpResponse {
        if (method == "PATCH") {
            return performPatch(base, body, contentType, csrf)
        }
        val connection = URL(base).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "plexus-vpn-android/0.2")
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        // api.plexus.ing and ru.api.plexus.ing are two names of the same first-party
        // machine surface; carrying the session across the mirror is deliberate.
        if (cookieHeader.isNotBlank()) connection.setRequestProperty("Cookie", cookieHeader)
        bearer?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        if (csrf) cookies["XSRF-TOKEN"]?.let { connection.setRequestProperty("X-XSRF-TOKEN", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", contentType)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        val code = connection.responseCode
        captureCookies(connection)
        if (code >= 500) {
            connection.disconnect()
            throw IOException("vpn host unavailable: $code")
        }
        val text = if (code in 200..299) {
            connection.inputStream.use { it.readBytes().decodeToString() }
        } else {
            null
        }
        connection.disconnect()
        return HttpResponse(code, text)
    }

    private fun performPatch(
        base: String,
        body: ByteArray?,
        contentType: String,
        csrf: Boolean,
    ): HttpResponse {
        val requestBody = (body ?: ByteArray(0)).toRequestBody(contentType.toMediaType())
        val request = Request.Builder()
            .url(base)
            .patch(requestBody)
            .header("Accept", "application/json")
            .header("User-Agent", "plexus-vpn-android/0.2")
            .apply {
                val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                bearer?.let { header("Authorization", "Bearer $it") }
                if (csrf) cookies["XSRF-TOKEN"]?.let { header("X-XSRF-TOKEN", it) }
            }
            .build()
        patchHttpClient.newCall(request).execute().use { response ->
            captureCookieHeaders(response.headers("Set-Cookie"))
            val code = response.code
            if (code >= 500) {
                throw IOException("vpn host unavailable: $code")
            }
            val text = if (code in 200..299) response.body.string() else null
            return HttpResponse(code, text)
        }
    }

    private fun captureCookies(connection: HttpURLConnection) {
        captureCookieHeaders(connection.headerFields.orEmpty()
            .filterKeys { it.equals("Set-Cookie", ignoreCase = true) }
            .values.flatten())
    }

    private fun captureCookieHeaders(values: List<String>) {
        var changed = false
        val next = cookies.toMutableMap()
        values.forEach { header ->
            val first = header.substringBefore(';')
            val name = first.substringBefore('=', "")
            val value = first.substringAfter('=', "")
            if (name in setOf("SESSION", "JSESSIONID", "XSRF-TOKEN") && value.isNotBlank()) {
                next[name] = value
                changed = true
            }
        }
        if (changed) {
            cookies = next
            store.save(next)
        }
    }
}
