package ing.plexus.vpn.core.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class XrayConfigCompilerTest {
    @Test
    fun replacesInboundsAndInjectsTheTunFd() {
        val input = """{"env":{"XRAY_TUN_FD":"stale","other":"keep"},"inbounds":[{"protocol":"socks","sniffing":{"enabled":true}}],"outbounds":[]}"""
        val output = XrayConfigCompiler.androidTunConfig(input, 42)
        val root = Json.parseToJsonElement(output).jsonObject
        assertEquals("42", root.getValue("env").jsonObject.getValue("xray.tun.fd").jsonPrimitive.content)
        assertFalse(root.getValue("env").jsonObject.containsKey("XRAY_TUN_FD"))
        assertEquals("keep", root.getValue("env").jsonObject.getValue("other").jsonPrimitive.content)
        val inbound = root.getValue("inbounds").jsonArray.single().jsonObject
        assertEquals("tun", inbound.getValue("protocol").jsonPrimitive.content)
        assertEquals("tun-in", inbound.getValue("tag").jsonPrimitive.content)
        val log = root.getValue("log").jsonObject
        assertEquals("none", log.getValue("access").jsonPrimitive.content)
        assertEquals(false, log.getValue("dnsLog").jsonPrimitive.content.toBoolean())
        assertFalse(log.containsKey("loglevel"))
    }
}
