package ing.plexus.vpn.engine.xray

import ing.plexus.vpn.core.control.EngineStartRequest
import ing.plexus.vpn.core.control.TransportEngine

/** Desktop engines are launched by the privileged service workstream. The JVM
 * shell keeps the module multiplatform without pretending desktop supervision
 * already exists. */
class JvmXrayTransportEngine : TransportEngine {
    override fun start(request: EngineStartRequest) {
        throw UnsupportedOperationException("desktop xray supervision is not implemented in WS-G")
    }

    override fun stop() = Unit

    override fun isRunning(): Boolean = false
}
