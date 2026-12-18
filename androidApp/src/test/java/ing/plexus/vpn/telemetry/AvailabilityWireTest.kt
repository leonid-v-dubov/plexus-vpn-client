package ing.plexus.vpn.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class AvailabilityWireTest {

    private fun sampleEvent(): AvailabilityEvent = AvailabilityEvent(
        id = UUID.randomUUID().toString(),
        kind = AvailabilityEvent.KindConnect,
        measuredAt = "2026-12-15T20:01:00Z",
        network = AvailabilityNetwork(type = "cellular", country = "ru", operatorMccMnc = "25001", roaming = false),
        route = AvailabilityRoute(protocol = "vless-reality", routeClass = "direct"),
        connect = AvailabilityConnect(success = false, failureClass = "ConnectTimeout", latencyMs = null, internetState = "ru-only"),
    )

    @Test
    fun `events survive the encode-decode roundtrip`() {
        val event = sampleEvent()
        val decoded = AvailabilityWire.decodeEvent(AvailabilityWire.encodeEvent(event))
        assertNotNull(decoded)
        assertEquals(event.id, decoded!!.id)
        assertEquals(event.kind, decoded.kind)
        assertEquals(event.measuredAt, decoded.measuredAt)
        assertEquals(event.network.operatorMccMnc, decoded.network.operatorMccMnc)
        assertEquals(event.route.routeClass, decoded.route.routeClass)
        assertEquals(event.connect!!.failureClass, decoded.connect!!.failureClass)
        assertEquals("ru-only", decoded.connect!!.internetState)
        assertEquals(1, decoded.delivery.uploadAttempts)
    }

    @Test
    fun `schema v2 measurement fields survive the queue roundtrip`() {
        val event = AvailabilityEvent(
            id = "v2", kind = AvailabilityEvent.KindHeartbeat, measuredAt = "2026-12-18T09:00:00Z",
            network = AvailabilityNetwork(type = "wifi", country = "ru", operatorMccMnc = null, roaming = false),
            route = AvailabilityRoute(protocol = "vless-reality", routeClass = "msk-relay"),
            heartbeat = AvailabilityHeartbeat(
                verifyFailed = 2,
                verifyFailedNoInternet = 1,
                verifyFailedInternetUnknown = 1,
                verifiedSeconds = 600,
                degradedSeconds = 20,
                outageSeconds = 7,
            ),
        )

        val decoded = AvailabilityWire.decodeEvent(AvailabilityWire.encodeEvent(event))!!

        assertEquals(1, decoded.heartbeat!!.verifyFailedNoInternet)
        assertEquals(1, decoded.heartbeat!!.verifyFailedInternetUnknown)
        assertEquals(600, decoded.heartbeat!!.verifiedSeconds)
        assertEquals(20, decoded.heartbeat!!.degradedSeconds)
        assertEquals(7, decoded.heartbeat!!.outageSeconds)
    }

    @Test
    fun `corrupt lines decode to null instead of crashing the queue read`() {
        assertNull(AvailabilityWire.decodeEvent("definitely not json"))
        assertNull(AvailabilityWire.decodeEvent("{\"id\":123}"))
        assertNull(AvailabilityWire.decodeEvent(""))
    }

    @Test
    fun `batch payload carries schema client and all events`() {
        val events = listOf(sampleEvent(), sampleEvent())
        val payload = AvailabilityWire.encodeBatch(1, "0.3.34", events)

        assertTrue(payload.startsWith("{\"schemaVersion\":1"))
        assertTrue(payload.contains("\"client\":{\"app\":\"android\",\"version\":\"0.3.34\"}"))
        assertTrue(payload.contains("\"events\":["))
        for (event in events) {
            assertTrue(payload.contains(event.id))
        }
    }

    @Test
    fun `batch encoding escapes hostile version strings`() {
        val version = "0.1\"evil\\injection\n"
        val payload = AvailabilityWire.encodeBatch(1, version, listOf(sampleEvent()))
        // The hand-rolled envelope must produce parseable JSON even with hostile input.
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(payload).jsonObject
        assertEquals(version, parsed["client"]!!.jsonObject["version"]!!.jsonPrimitive.content)
        assertEquals(1, parsed["schemaVersion"]!!.jsonPrimitive.int)
    }

    @Test
    fun `heartbeat keys pin bucket network and route`() {
        val base = AvailabilityEvent(
            id = "a", kind = AvailabilityEvent.KindHeartbeat, measuredAt = "2026-12-15T20:00:00Z",
            network = AvailabilityNetwork(type = "wifi", country = "ru", operatorMccMnc = null, roaming = false),
            route = AvailabilityRoute(protocol = "vless-reality", routeClass = "msk-relay"),
        )
        val sameCohort = base.copy(id = "b")
        val otherBucket = base.copy(measuredAt = "2026-12-15T20:15:00Z")
        val otherRoute = base.copy(route = base.route.copy(routeClass = "direct"))

        assertEquals(base.heartbeatKey, sameCohort.heartbeatKey)
        assertTrue(base.heartbeatKey != otherBucket.heartbeatKey)
        assertTrue(base.heartbeatKey != otherRoute.heartbeatKey)
        assertNull(base.copy(kind = AvailabilityEvent.KindConnect).heartbeatKey)
    }
}
