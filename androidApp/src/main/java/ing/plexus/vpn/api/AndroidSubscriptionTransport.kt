package ing.plexus.vpn.api

import ing.plexus.vpn.BuildConfig
import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.api.VkturnMintTransport
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.net.URLConnection
import javax.net.ssl.SSLException

/** Android HTTPS transport. Redirects are deliberately not followed: the
 * subscription URL is credential material and must not be replayed to a host
 * chosen by a redirect response. Certificate validation stays the platform
 * default strict chain validation. The [open] hook lets vkturn control-plane
 * requests ride `Network.openConnection` on the underlying physical network
 * instead of the process-default route while a tunnel is up. */
class AndroidSubscriptionTransport(
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : SubscriptionTransport, VkturnMintTransport {
    override fun GET(url: String, accept: String): SubscriptionTransportResult {
        val connection = openConnection(url) ?: return SubscriptionTransportResult.Failure(
            SubscriptionTransportFailureKind.InvalidUrl,
        )
        connection.setRequestProperty("Accept", accept)
        return exchange(connection) {}
    }

    override fun POST(url: String, jsonBody: String): SubscriptionTransportResult {
        val connection = openConnection(url) ?: return SubscriptionTransportResult.Failure(
            SubscriptionTransportFailureKind.InvalidUrl,
        )
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        return exchange(connection) {
            connection.outputStream.use { stream -> stream.write(jsonBody.encodeToByteArray()) }
        }
    }

    private fun openConnection(url: String): HttpURLConnection? {
        if (!url.startsWith("https://")) return null
        return try {
            open(URL(url)) as HttpURLConnection
        } catch (_: MalformedURLException) {
            null
        } catch (_: ClassCastException) {
            null
        } catch (_: IOException) {
            // openConnection does no network I/O for HTTPS URLs; a malformed or
            // unhandled scheme surfaces here and is not a network failure.
            null
        }
    }

    private fun exchange(
        connection: HttpURLConnection,
        writeBody: () -> Unit,
    ): SubscriptionTransportResult {
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "plexus-vpn-android/" + BuildConfig.VERSION_NAME + " logical-exits/2")
        return try {
            writeBody()
            val code = connection.responseCode
            if (code !in 200..299) {
                SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Http, code)
            } else {
                val body = connection.inputStream.use { it.readBytes().decodeToString() }
                val headers = connection.headerFields.orEmpty()
                    .mapNotNull { (key, values) ->
                        val value = values.firstOrNull()
                        if (key.isNullOrBlank() || value.isNullOrBlank()) null else key.lowercase() to value
                    }
                    .toMap()
                SubscriptionTransportResult.Success(SubscriptionHttpResponse(code, body, headers))
            }
        } catch (_: SSLException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Tls)
        } catch (_: IOException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        } catch (_: RuntimeException) {
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        } finally {
            connection.disconnect()
        }
    }
}
