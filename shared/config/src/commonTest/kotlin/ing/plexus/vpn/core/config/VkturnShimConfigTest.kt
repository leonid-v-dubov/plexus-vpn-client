package ing.plexus.vpn.core.config

import ing.plexus.vpn.core.domain.VkturnMetadata
import ing.plexus.vpn.core.domain.VkturnTerminator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VkturnShimConfigTest {
    @Test
    fun `prefers plain udp turn urls`() {
        val target = VkturnShimConfig.selectTurnTarget(
            listOf(
                "turn:91.231.135.91:19302?transport=tcp",
                "turn:91.231.135.146:19302",
            ),
        )
        assertEquals(VkturnShimConfig.TurnTarget(server = "91.231.135.146:19302"), target)
    }

    @Test
    fun `falls back to tcp transport when no udp url exists`() {
        val target = VkturnShimConfig.selectTurnTarget(
            listOf("turns:193.203.43.33:443", "turn:91.231.135.91:19302?transport=tcp"),
        )
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "91.231.135.91:19302", useTcp = true),
            target,
        )
    }

    @Test
    fun `turns urls select tls with sni`() {
        val target = VkturnShimConfig.selectTurnTarget(listOf("turns:193.203.43.33:443"))
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "193.203.43.33:443", useTls = true, sni = "193.203.43.33"),
            target,
        )
    }

    @Test
    fun `rejects malformed and non-turn urls`() {
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("http://example.invalid", "turn:")))
        assertNull(VkturnShimConfig.selectTurnTarget(emptyList()))
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:host:notaport")))
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:host:99999")))
    }

    @Test
    fun `rejects relays outside vk operated space`() {
        // attacker-controlled relay: plausible shape, foreign network
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:203.0.113.99:3478")))
        // hostnames are unverifiable at this layer and never observed in harvests
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:relay.example:3478")))
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turns:relay.example:443")))
        // just outside the observed /22 families
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:91.231.136.1:19302")))
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:193.203.44.1:19302")))
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:91.231.131.255:19302")))
        // octal-style leading zeros must not smuggle a different interpretation
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:091.231.135.91:19302")))
        // ipv6 literals are not part of the measured surface
        assertNull(VkturnShimConfig.selectTurnTarget(listOf("turn:[2a00::1]:3478")))
    }

    @Test
    fun `accepts both vk relay families including prefix edges`() {
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "91.231.132.1:19302"),
            VkturnShimConfig.selectTurnTarget(listOf("turn:91.231.132.1:19302")),
        )
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "91.231.135.255:19302"),
            VkturnShimConfig.selectTurnTarget(listOf("turn:91.231.135.255:19302")),
        )
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "193.203.40.1:19302"),
            VkturnShimConfig.selectTurnTarget(listOf("turn:193.203.40.1:19302")),
        )
        assertEquals(
            VkturnShimConfig.TurnTarget(server = "193.203.43.255:19302"),
            VkturnShimConfig.selectTurnTarget(listOf("turn:193.203.43.255:19302")),
        )
    }

    @Test
    fun `assembles the shim config json`() {
        val fp = "abcdef0123456789".repeat(4)
        val metadata = VkturnMetadata(
            version = 2,
            terminators = listOf(VkturnTerminator("msk1", "10.9.0.1", 46001, fp)),
            kid = "0123456789abcdef",
            userSecret = "c2VjcmV0",
            streams = 2,
        )
        val json = VkturnShimConfig.buildShimConfigJson(
            metadata = metadata,
            terminator = metadata.terminators.first(),
            target = VkturnShimConfig.TurnTarget(server = "10.0.0.2:19302"),
            debugLog = true,
        )
        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals("10.0.0.2:19302", root.getValue("turn").jsonPrimitive.content)
        assertEquals("c2VjcmV0", root.getValue("secret").jsonPrimitive.content)
        assertEquals("0123456789abcdef", root.getValue("kid").jsonPrimitive.content)
        assertEquals(fp, root.getValue("certfp").jsonPrimitive.content)
        assertEquals("10.9.0.1:46001", root.getValue("peer").jsonPrimitive.content)
        assertEquals("2", root.getValue("streams").jsonPrimitive.content)
        assertTrue(root.getValue("debug_log").jsonPrimitive.content.toBoolean())
        assertTrue(!root.containsKey("turn_tls") && !root.containsKey("turn_tcp"))
    }

    @Test
    fun `tls target emits sni`() {
        val metadata = VkturnMetadata(
            version = 1,
            terminators = listOf(VkturnTerminator("msk1", "10.9.0.1", 46001)),
            userSecret = "c2VjcmV0",
            streams = 2,
        )
        val json = VkturnShimConfig.buildShimConfigJson(
            metadata = metadata,
            terminator = metadata.terminators.first(),
            target = VkturnShimConfig.TurnTarget(
                server = "relay.example:443",
                useTls = true,
                sni = "relay.example",
            ),
        )
        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals("true", root.getValue("turn_tls").jsonPrimitive.content)
        assertEquals("relay.example", root.getValue("turn_sni").jsonPrimitive.content)
    }
    @Test
    fun `directudp carrier omits turn fields and carries the carrier key`() {
        val metadata = VkturnMetadata(
            version = 1,
            terminators = listOf(VkturnTerminator(id = "msk1", host = "203.0.113.7", port = 46001)),
            userSecret = "secret-material",
            streams = 2,
        )
        val json = Json.parseToJsonElement(
            VkturnShimConfig.buildShimConfigJson(
                metadata = metadata,
                terminator = metadata.terminators.first(),
                target = null,
                carrier = VkturnShimConfig.VkturnCarrier.DirectUdp,
            ),
        ).jsonObject
        assertEquals("directudp", json["carrier"]?.jsonPrimitive?.content)
        assertEquals("203.0.113.7:46001", json["peer"]?.jsonPrimitive?.content)
        assertTrue("turn" !in json)
        assertTrue("turn_tls" !in json)
    }

    @Test
    fun `turn carrier still requires a target`() {
        val metadata = VkturnMetadata(
            version = 1,
            terminators = listOf(VkturnTerminator(id = "msk1", host = "203.0.113.7", port = 46001)),
            userSecret = "secret-material",
            streams = 2,
        )
        var threw = false
        try {
            VkturnShimConfig.buildShimConfigJson(
                metadata = metadata,
                terminator = metadata.terminators.first(),
                target = null,
            )
        } catch (expected: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}

