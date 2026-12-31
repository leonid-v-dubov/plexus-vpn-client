package ing.plexus.vpn.api

import ing.plexus.vpn.BuildConfig
import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.api.VkturnMintTransport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLException

/** HTTPS transport that performs the TLS handshake with a fragmented
 * ClientHello flight (see [FragmentingTlsChannel]) so that stateful DPI
 * classifiers matching browser-class ClientHellos inside one segment fail
 * to reassemble the stream. This is the zapret-primitive answer to the
 * fingerprint+SNI filter documented in the December 2026 MGTS incident:
 * the server cannot change what a client sends, so evasion lives entirely
 * in how the bytes are segmented on the wire.
 *
 * The HTTP exchange is a hand-rolled minimal HTTP/1.1 implementation because
 * neither HttpURLConnection nor okhttp can ride a manually driven TLS engine.
 * Strict platform certificate validation is preserved verbatim through the
 * default SSLContext; redirects are not followed, matching
 * [AndroidSubscriptionTransport]. Intended as the FALLBACK transport: it is
 * slower (fragment delays) and should run after the conventional transports
 * fail with Tls/Network errors, never as the primary path. */
class DpiEvadingSubscriptionTransport(
    private val fragmentBytes: Int = FragmentingTlsChannel.DefaultFragmentBytes,
    private val fragmentDelayMs: Long = FragmentingTlsChannel.DefaultFragmentDelayMs,
    private val bindSocket: (Socket) -> Unit = {},
) : SubscriptionTransport, VkturnMintTransport {

    override fun GET(url: String, accept: String): SubscriptionTransportResult =
        exchange(url, "GET", null, mapOf("Accept" to accept))

    override fun POST(url: String, jsonBody: String): SubscriptionTransportResult =
        exchange(url, "POST", jsonBody, mapOf("Content-Type" to "application/json"))

    private fun exchange(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): SubscriptionTransportResult {
        val parsed = try {
            URL(url)
        } catch (_: Exception) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        }
        if (!parsed.protocol.equals("https")) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        }
        val host = parsed.host ?: return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        val port = if (parsed.port > 0) parsed.port else 443
        val path = buildString {
            append(parsed.path.ifEmpty { "/" })
            parsed.query?.let { append('?').append(it) }
        }
        return try {
            val response = executeHttp(parsed, host, port, path, method, body, headers)
            if (response.status !in 200..299) {
                SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, response.status)
            } else {
                if (response.body.length > AndroidSubscriptionTransport.MaxBodyBytes) {
                    SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
                } else {
                    SubscriptionTransportResult.Success(response)
                }
            }
        } catch (_: SSLException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Tls)
        } catch (_: IOException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        } catch (_: RuntimeException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        }
    }

    /** Visible for tests: performs the whole round trip and returns the raw
     * response. Kept package-internal so tests in the same package can drive
     * it against loopback servers. */
    internal fun executeHttp(
        url: URL,
        host: String,
        port: Int,
        path: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): SubscriptionHttpResponse {
        val socket = Socket()
        try {
            bindSocket(socket)
            socket.connect(InetSocketAddress(host, port), ConnectTimeoutMs)
            socket.soTimeout = ReadTimeoutMs
            val channel = FragmentingTlsChannel(socket, host, port,
                fragmentBytes = fragmentBytes, fragmentDelayMs = fragmentDelayMs)
            try {
                channel.handshake()
                val requestBytes = buildRequest(host, port, path, method, body, headers)
                channel.write(requestBytes)
                return readResponse(channel)
            } finally {
                channel.close()
            }
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun buildRequest(
        host: String,
        port: Int,
        path: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ByteArray {
        val sb = StringBuilder()
        sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(host)
        if (port != 443) sb.append(':').append(port)
        sb.append("\r\n")
        sb.append("User-Agent: plexus-vpn-android/").append(BuildConfig.VERSION_NAME).append(" logical-exits/2 dpi-evasion\r\n")
        for ((key, value) in headers) sb.append(key).append(": ").append(value).append("\r\n")
        val bodyBytes = body?.encodeToByteArray()
        if (bodyBytes != null) sb.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        val head = sb.toString().encodeToByteArray()
        return if (bodyBytes != null) head + bodyBytes else head
    }

    private fun readResponse(channel: FragmentingTlsChannel): SubscriptionHttpResponse {
        val deadline = System.currentTimeMillis() + ReadTimeoutMs + BodyGraceMs
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var headerEnd = -1
        while (true) {
            if (System.currentTimeMillis() > deadline) throw IOException("response deadline")
            val read = try {
                channel.read(chunk, 0, chunk.size)
            } catch (e: java.net.SocketTimeoutException) {
                throw IOException("response read timeout")
            }
            if (read < 0) break
            buffer.write(chunk, 0, read)
            val bytes = buffer.toByteArray()
            if (headerEnd < 0) headerEnd = indexOfHeaderEnd(bytes)
            if (bytes.size > MaxResponseBytes) throw IOException("response too large")
            if (headerEnd >= 0) {
                // Connection: close — body completes at EOF; loop continues
            }
        }
        val bytes = buffer.toByteArray()
        if (headerEnd < 0) throw IOException("malformed response: no header terminator")
        val head = bytes.copyOfRange(0, headerEnd).toString(Charsets.ISO_8859_1)
        val bodyBytes = bytes.copyOfRange(headerEnd + 4, bytes.size)
        val lines = head.split("\r\n")
        val statusParts = lines.firstOrNull()?.split(' ') ?: throw IOException("malformed status line")
        if (statusParts.size < 2) throw IOException("malformed status line")
        val code = statusParts[1].toIntOrNull() ?: throw IOException("malformed status code")
        val responseHeaders = lines.drop(1)
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
            }
            .toMap()
        return SubscriptionHttpResponse(code, bodyBytes.toString(Charsets.UTF_8), responseHeaders)
    }

    private fun indexOfHeaderEnd(bytes: ByteArray): Int {
        if (bytes.size < 4) return -1
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return -1
    }

    companion object {
        const val ConnectTimeoutMs = 10_000
        const val ReadTimeoutMs = 15_000
        const val BodyGraceMs = 30_000L
        const val MaxResponseBytes = 2 * 1024 * 1024 + 64 * 1024
    }
}
