package ing.plexus.vpn.core.control

/** Parsed form of the local network key used for health evidence and route
 * selection. The key itself remains the privacy-preserving string produced by
 * the platform layer; this model only makes its already-encoded transport and
 * country explicit policy inputs. */
data class NetworkKeyFacts(
    val raw: String,
    val transport: NetworkTransport,
    val country: String?,
) {
    companion object {
        private val CountryPattern = Regex(";cc=([a-z]{2})(?:$|;)")

        fun parse(raw: String): NetworkKeyFacts {
            val transportToken = raw
                .substringBefore(';')
                .substringBefore(':')
                .lowercase()
            val transport = when (transportToken) {
                "wifi" -> NetworkTransport.Wifi
                "cellular" -> NetworkTransport.Cellular
                "ethernet" -> NetworkTransport.Ethernet
                "other" -> NetworkTransport.Other
                "offline" -> NetworkTransport.Offline
                "unknown" -> NetworkTransport.Unknown
                else -> NetworkTransport.Unrecognized
            }
            return NetworkKeyFacts(
                raw = raw,
                transport = transport,
                country = CountryPattern.find(raw)?.groupValues?.get(1),
            )
        }
    }
}

enum class NetworkTransport {
    Wifi,
    Cellular,
    Ethernet,
    Other,
    Offline,
    Unknown,
    Unrecognized,
}
