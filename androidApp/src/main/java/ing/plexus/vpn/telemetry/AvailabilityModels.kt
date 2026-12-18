package ing.plexus.vpn.telemetry

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Opt-in availability reporting models. Everything here is deliberately coarse:
 * network cohorts (never names), route class/protocol (never endpoint ids,
 * addresses or route ids), outcome classes and counters. The reporter's account
 * never appears — the server derives its own keyed pseudonym at ingest time.
 */

@Serializable
data class AvailabilityNetwork(
    val type: String,
    val country: String? = null,
    val operatorMccMnc: String? = null,
    val roaming: Boolean? = null,
)

@Serializable
data class AvailabilityRoute(
    val protocol: String,
    val routeClass: String,
)

@Serializable
data class AvailabilityConnect(
    val success: Boolean,
    val failureClass: String? = null,
    val latencyMs: Long? = null,
    /** Coarse direct-internet context measured outside the tunnel for failed
     *  attempts: global / ru-only / none / unknown. Null is a legacy or not yet
     *  classified measurement, never a host or target identity. */
    val internetState: String? = null,
)

@Serializable
data class AvailabilityHeartbeat(
    val verifyOk: Int = 0,
    val verifyFailed: Int = 0,
    val trafficProven: Int = 0,
    val bucketMinutes: Int = 15,
    /** Subsets of verifyFailed excluded from VPN evidence because the direct
     *  internet baseline itself was down or could not be established. */
    val verifyFailedNoInternet: Int = 0,
    val verifyFailedInternetUnknown: Int = 0,
    /** Client-side aggregated seconds inside this coarse bucket. The exact
     *  transition timestamps never leave the device; only the bucket totals do. */
    val verifiedSeconds: Int = 0,
    val degradedSeconds: Int = 0,
    val outageSeconds: Int = 0,
)

@Serializable
data class AvailabilityDelivery(
    // Total upload attempts including the terminal successful one: a freshly
    // recorded event carries 1 for the delivery it is waiting for, every
    // failed flush increments it. The server's "delayed delivery" evidence is
    // exactly the events landing above 1.
    val uploadAttempts: Int = 1,
    val blockedWhileOnline: Boolean = false,
)

/** One queued measurement. Heartbeat entries are mutable while their 15-minute
 *  bucket is open: later ticks of the same network+route cohort increment the
 *  counters in place instead of appending raw per-minute rows. */
@Serializable
data class AvailabilityEvent(
    val id: String,
    val kind: String,
    val measuredAt: String,
    val network: AvailabilityNetwork,
    val route: AvailabilityRoute,
    val connect: AvailabilityConnect? = null,
    val heartbeat: AvailabilityHeartbeat? = null,
    val delivery: AvailabilityDelivery = AvailabilityDelivery(),
) {
    /** Heartbeat buckets merge only inside one exact measurement cohort — the
     *  bucket start, the network facts and the route all pin the identity. */
    val heartbeatKey: String?
        get() = if (kind != KindHeartbeat) null else
            listOf(measuredAt, network.type, network.country ?: "", network.operatorMccMnc ?: "",
                network.roaming?.toString() ?: "", route.protocol, route.routeClass).joinToString("|")

    companion object {
        const val KindConnect = "connect"
        const val KindHeartbeat = "heartbeat"
    }
}

object AvailabilityWire {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeEvent(event: AvailabilityEvent): String =
        json.encodeToString(AvailabilityEvent.serializer(), event)

    fun decodeEvent(line: String): AvailabilityEvent? = runCatching {
        json.decodeFromString(AvailabilityEvent.serializer(), line)
    }.getOrNull()

    /** Upload payload shape the server validates: schema version, coarse client
     *  identity (platform + version — no device or install identifiers) and the
     *  event list. */
    fun encodeBatch(schemaVersion: Int, appVersion: String, events: List<AvailabilityEvent>): String {
        val payload = StringBuilder(64 * 1024)
        payload.append("{\"schemaVersion\":").append(schemaVersion)
        payload.append(",\"client\":{\"app\":\"android\",\"version\":")
        appendJsonString(payload, appVersion)
        payload.append("},\"events\":[")
        events.forEachIndexed { index, event ->
            if (index > 0) payload.append(',')
            payload.append(encodeEvent(event))
        }
        payload.append("]}")
        return payload.toString()
    }

    private fun appendJsonString(target: StringBuilder, value: String) {
        target.append('"')
        for (char in value) {
            when (char) {
                '"' -> target.append("\\\"")
                '\\' -> target.append("\\\\")
                '\n' -> target.append("\\n")
                '\r' -> target.append("\\r")
                '\t' -> target.append("\\t")
                else -> if (char < ' ') target.append(String.format("\\u%04x", char.code)) else target.append(char)
            }
        }
        target.append('"')
    }
}

fun TransportProtocol.availabilityWire(): String = when (this) {
    TransportProtocol.VlessReality -> "vless-reality"
    TransportProtocol.VlessTls -> "vless-tls"
    TransportProtocol.VlessXhttp -> "vless-xhttp"
    TransportProtocol.AmneziaWg -> "amnezia-wg"
    TransportProtocol.Unsupported -> "unknown"
}

fun EndpointRouteClass.availabilityWire(): String = when (this) {
    EndpointRouteClass.MskRelay -> "msk-relay"
    EndpointRouteClass.Direct -> "direct"
    EndpointRouteClass.XhttpFallback -> "xhttp-fallback"
    EndpointRouteClass.Unknown -> "unknown"
}

fun Endpoint.availabilityRoute(): AvailabilityRoute =
    AvailabilityRoute(protocol.availabilityWire(), routeClass.availabilityWire())
