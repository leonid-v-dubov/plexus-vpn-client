package ing.plexus.vpn.engine.xray

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.os.Build
import android.os.Process
import android.system.OsConstants
import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.core.control.TransportEngine
import libXray.DialerController
import libXray.LibXray
import libXray.ProcessFinder
import org.json.JSONObject
import java.net.InetSocketAddress

/** Android libXray adapter. libXray owns the single Go runtime in this
 * process; do not load another independently built gomobile library beside it. */
class AndroidXrayTransportEngine(context: Context) : TransportEngine {
    private val connectivityManager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var runningOwnerGeneration = 0L

    override fun start(request: EngineStartRequest) {
        synchronized(lock) {
            if (request.ownerGeneration != 0L && running && runningOwnerGeneration > request.ownerGeneration) {
                throw java.util.concurrent.CancellationException("engine start superseded")
            }
            if (running) stopLocked()
            val controller = object : DialerController {
                override fun protectFd(fd: Long): Boolean = request.protectSocket(fd.toInt())
            }
            LibXray.registerDialerController(controller)
            LibXray.registerProcessFinder(connectionOwnerFinder, Build.VERSION.SDK_INT.toLong())
            LibXray.setDNS(controller, (request.bootstrapDnsServer ?: DefaultBootstrapDns) + ":53")
            val payload = """{"xrayJson":${JSONObject.quote(request.engineConfigJson)}}"""
            val response = invoke("runXray", payload)
            if (!response.optBoolean("success")) {
                runCatching { LibXray.resetDNS() }
                runCatching { LibXray.registerProcessFinder(null, 0L) }
                throw IllegalStateException(response.optString("error", "xray start failed"))
            }
            running = true
            runningOwnerGeneration = request.ownerGeneration
        }
    }

    override fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    /** Stops only the engine generation this caller can still own. A cleanup
     * thread may enter the lock after a replacement start; in that case the
     * newer generation belongs to the replacement connect and must survive. */
    fun stopIfOwnerNotSuperseded(ownerGeneration: Long) {
        synchronized(lock) {
            if (ownerGeneration == 0L || !running || runningOwnerGeneration <= ownerGeneration) stopLocked()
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

    private companion object {
        const val DefaultBootstrapDns = "1.1.1.1"
    }

    private fun stopLocked() {
        runCatching { invoke("stopXray", "{}") }
        runCatching { LibXray.resetDNS() }
        runCatching { LibXray.registerProcessFinder(null, 0L) }
        running = false
        runningOwnerGeneration = 0L
    }

    private val connectionOwnerFinder = object : ProcessFinder {
        override fun findProcessByConnection(
            network: String,
            srcIP: String,
            srcPort: Long,
            destIP: String,
            destPort: Long,
        ): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Process.INVALID_UID.toLong()
            val protocol = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return Process.INVALID_UID.toLong()
            }
            return runCatching {
                val local = InetSocketAddress(InetAddresses.parseNumericAddress(srcIP), srcPort.toInt())
                val remote = InetSocketAddress(InetAddresses.parseNumericAddress(destIP), destPort.toInt())
                connectivityManager?.getConnectionOwnerUid(protocol, local, remote)?.toLong()
                    ?: Process.INVALID_UID.toLong()
            }.getOrDefault(Process.INVALID_UID.toLong())
        }
    }

    private fun invoke(method: String, payload: String): JSONObject {
        val request = """{"apiVersion":3,"method":"$method","payload":$payload}"""
        return JSONObject(LibXray.invoke(request))
    }
}
