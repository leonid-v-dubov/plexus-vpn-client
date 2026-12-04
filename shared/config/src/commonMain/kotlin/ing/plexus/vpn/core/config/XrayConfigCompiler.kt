package ing.plexus.vpn.core.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Deterministic xray configuration compiler. The production backend emits a
 * desktop-style config with a SOCKS inbound for third-party clients. Android
 * replaces exactly that inbound shape with xray-core's native TUN inbound and
 * injects the runtime file descriptor at start time. */
object XrayConfigCompiler {
    private val json = Json

    fun androidTunConfig(clientConfigJson: String, tunFd: Int): String {
        val input = Json.parseToJsonElement(clientConfigJson).jsonObject
        val out = input.toMutableMap()
        val existingEnv = input["env"] as? JsonObject
        val env = existingEnv?.toMutableMap() ?: mutableMapOf()
        env.remove("XRAY_TUN_FD")
        env["xray.tun.fd"] = JsonPrimitive(tunFd.toString())
        out["env"] = JsonObject(env)
        val existingLog = input["log"] as? JsonObject
        val log = existingLog?.toMutableMap() ?: mutableMapOf()
        log.remove("loglevel")
        log["logLevel"] = JsonPrimitive("warning")
        log["access"] = JsonPrimitive("none")
        log["dnsLog"] = JsonPrimitive(false)
        out["log"] = JsonObject(log)
        out["inbounds"] = JsonArray(listOf(tunInbound(input)))
        return json.encodeToString(JsonObject.serializer(), JsonObject(out))
    }

    private fun tunInbound(input: JsonObject): JsonObject {
        val firstInbound = (input["inbounds"] as? JsonArray)?.firstOrNull() as? JsonObject
        val sniffing = firstInbound?.get("sniffing") as? JsonObject ?: buildJsonObject {
            put("enabled", true)
            put("destOverride", JsonArray(listOf(JsonPrimitive("http"), JsonPrimitive("tls"), JsonPrimitive("quic"))))
        }
        return buildJsonObject {
            put("tag", "tun-in")
            put("protocol", "tun")
            put("settings", buildJsonObject {
                put("name", "xray_tun")
                put("mtu", 1500)
            })
            put("sniffing", sniffing)
        }
    }
}
