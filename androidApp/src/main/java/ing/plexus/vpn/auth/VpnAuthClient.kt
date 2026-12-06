package ing.plexus.vpn.auth

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Small client for the machine-API host family (api.plexus.ing): sign-in and
 * provisioning rows live there so the vpn.* web host can ride the Cloudflare proxy.
 * Uses platform TLS validation and never follows redirects: login responses must
 * not be replayed to a redirect-chosen host. The edge rewrites the bare product
 * namespaces onto the backend rows: /auth/... is central auth, /vpn/... the core's
 * client API. */
class VpnAuthClient(private val store: EncryptedAuthStore) {
    private val hosts = listOf("https://api.plexus.ing", "https://ru.api.plexus.ing")
    @Volatile private var hostIndex = 0
    @Volatile private var cookies = store.load()

    val signedIn: Boolean get() = cookies.containsKey("SESSION") || cookies.containsKey("JSESSIONID")

    fun googleClientId(): String? {
        val json = request("GET", "/auth/providers", null, csrf = false) ?: return null
        return runCatching { JSONObject(json).optString("googleClientId").ifBlank { null } }.getOrNull()
    }

    fun login(email: String, password: String): Boolean {
        csrf()
        val body = JSONObject().put("email", email).put("password", password).toString()
        return request("POST", "/auth/login", body, csrf = true) != null
    }

    fun google(idToken: String): Boolean {
        csrf()
        val body = JSONObject().put("idToken", idToken).toString()
        return request("POST", "/auth/google", body, csrf = true) != null
    }

    fun provision(): String? {
        csrf()
        val response = request("POST", "/vpn/provision", "{\"aup\":true}", csrf = true) ?: return null
        return runCatching { JSONObject(response).optString("subscriptionUrl").ifBlank { null } }.getOrNull()
    }

    fun logout() {
        csrf()
        request("POST", "/auth/logout", "{}", csrf = true)
        clear()
    }

    fun clear() {
        cookies = emptyMap()
        store.clear()
    }

    private fun csrf() {
        request("GET", "/auth/csrf", null, csrf = false)
    }

    private fun request(method: String, path: String, body: String?, csrf: Boolean): String? {
        val start = hostIndex
        repeat(hosts.size) { offset ->
            val index = (start + offset) % hosts.size
            try {
                val result = perform(hosts[index] + path, method, body, csrf)
                hostIndex = index
                return result
            } catch (_: IOException) {
                // try the mirror entry once
            }
        }
        return null
    }

    private fun perform(base: String, method: String, body: String?, csrf: Boolean): String? {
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
        if (csrf) cookies["XSRF-TOKEN"]?.let { connection.setRequestProperty("X-XSRF-TOKEN", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
        }
        val code = connection.responseCode
        captureCookies(connection)
        if (code >= 500) {
            connection.disconnect()
            throw IOException("vpn host unavailable: $code")
        }
        if (code !in 200..299) {
            connection.disconnect()
            return null
        }
        val text = connection.inputStream.use { it.readBytes().decodeToString() }
        connection.disconnect()
        return text
    }

    private fun captureCookies(connection: HttpURLConnection) {
        val values = connection.headerFields.orEmpty()
            .filterKeys { it.equals("Set-Cookie", ignoreCase = true) }
            .values.flatten()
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
