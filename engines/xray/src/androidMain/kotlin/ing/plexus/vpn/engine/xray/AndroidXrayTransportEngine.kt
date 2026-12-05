package ing.plexus.vpn.engine.xray

import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.core.control.TransportEngine
import libXray.DialerController
import libXray.LibXray
import org.json.JSONObject

/** Android libXray adapter. libXray owns the single Go runtime in this
 * process; do not load another independently built gomobile library beside it. */
class AndroidXrayTransportEngine : TransportEngine {
    private val lock = Any()
    @Volatile private var running = false

    override fun start(request: EngineStartRequest) {
        synchronized(lock) {
            if (running) stopLocked()
            val controller = object : DialerController {
                override fun protectFd(fd: Long): Boolean = request.protectSocket(fd.toInt())
            }
            LibXray.registerDialerController(controller)
            LibXray.setDNS(controller, "1.1.1.1:53")
            val payload = """{"xrayJson":${JSONObject.quote(request.engineConfigJson)}}"""
            val response = invoke("runXray", payload)
            if (!response.optBoolean("success")) {
                runCatching { LibXray.resetDNS() }
                throw IllegalStateException(response.optString("error", "xray start failed"))
            }
            running = true
        }
    }

    override fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    override fun isRunning(): Boolean {
        if (!running) return false
        val state = runCatching {
            val response = invoke("getXrayState", "{}")
            response.optJSONObject("data")?.optBoolean("running")
        }.getOrNull()
        if (state == false) running = false
        return state ?: running
    }

    private fun stopLocked() {
        runCatching { invoke("stopXray", "{}") }
        runCatching { LibXray.resetDNS() }
        running = false
    }

    private fun invoke(method: String, payload: String): JSONObject {
        val request = """{"apiVersion":3,"method":"$method","payload":$payload}"""
        return JSONObject(LibXray.invoke(request))
    }
}
