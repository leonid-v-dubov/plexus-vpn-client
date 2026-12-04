package ing.plexus.vpn.api

import ing.plexus.vpn.core.api.SubscriptionTransport
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class AndroidSubscriptionTransport : SubscriptionTransport {
    override fun GET(url: String, accept: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", accept)
        connection.setRequestProperty("User-Agent", "plexus-vpn-android-proof/0.1")
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("subscription HTTP $code")
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }
}
