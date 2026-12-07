package ing.plexus.vpn.api

import ing.plexus.vpn.BuildConfig
import ing.plexus.vpn.core.api.SubscriptionHttpResponse
import ing.plexus.vpn.core.api.SubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import javax.net.ssl.SSLException

/** Android HTTPS transport. Redirects are deliberately not followed: the
 * subscription URL is credential material and must not be replayed to a host
 * chosen by a redirect response. Certificate validation stays the platform
 * default strict chain validation. */
class AndroidSubscriptionTransport : SubscriptionTransport {
    override fun GET(url: String, accept: String): SubscriptionTransportResult {
        if (!url.startsWith("https://")) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        }
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: MalformedURLException) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        } catch (_: ClassCastException) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.InvalidUrl)
        } catch (_: IOException) {
            return SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        }
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("User-Agent", "plexus-vpn-android/" + BuildConfig.VERSION_NAME + " logical-exits/2")
        return try {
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
