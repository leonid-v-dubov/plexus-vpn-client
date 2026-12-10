package ing.plexus.vpn.vkturnharvest

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

data class HarvestHttpReply(val status: Int, val body: String)

fun interface HarvestHttpTransport {
    /** Blocking POST. Throws IOException on transport failure. Must not follow redirects. */
    fun post(url: String, contentType: String, body: ByteArray, timeoutMs: Int): HarvestHttpReply
}

/**
 * HttpURLConnection transport for credential harvest requests.
 *
 * The [open] hook allows the VPN service to pass `Network::openConnection` so
 * harvest traffic can intentionally stay outside the active tunnel.
 */
class UrlConnectionHarvestTransport(
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : HarvestHttpTransport {
    override fun post(url: String, contentType: String, body: ByteArray, timeoutMs: Int): HarvestHttpReply {
        val target = URL(url)
        if (target.protocol != "https") {
            throw IOException("unsupported-url-scheme")
        }
        val connection = open(target) as? HttpURLConnection
            ?: throw IOException("unsupported-url-connection")
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", contentType)
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            connection.setRequestProperty("User-Agent", DESKTOP_CHROME_USER_AGENT)
            connection.setRequestProperty("Origin", "https://myteam.mail.ru")
            connection.setRequestProperty("Referer", "https://myteam.mail.ru/")
            connection.outputStream.use { output -> output.write(body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.use(::readCappedUtf8).orEmpty()
            return HarvestHttpReply(status = status, body = responseBody)
        } finally {
            connection.disconnect()
        }
    }

    private fun readCappedUtf8(input: InputStream): String {
        val buffer = ByteArray(8192)
        val output = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            val accepted = minOf(read, MAX_BODY_BYTES - total)
            if (accepted > 0) {
                output.write(buffer, 0, accepted)
                total += accepted
            }
            if (total >= MAX_BODY_BYTES) break
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val MAX_BODY_BYTES = 262_144
        const val DESKTOP_CHROME_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
