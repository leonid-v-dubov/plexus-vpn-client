package ing.plexus.vpn.core.control

enum class ConnectionPhase {
    Idle,
    Selecting,
    Connecting,
    Connected,
    Degraded,
    Reconnecting,
    Stopped,
    Error,
}

data class ConnectionSnapshot(
    val phase: ConnectionPhase = ConnectionPhase.Idle,
    val endpointId: String? = null,
    val sinceEpochSeconds: Long? = null,
    val error: String? = null,
)

class ConnectionStateMachine(
    var snapshot: ConnectionSnapshot = ConnectionSnapshot(),
) {
    fun selecting(endpointId: String) {
        snapshot = ConnectionSnapshot(ConnectionPhase.Selecting, endpointId)
    }

    fun connecting(endpointId: String) {
        snapshot = ConnectionSnapshot(ConnectionPhase.Connecting, endpointId)
    }

    fun connected(endpointId: String, sinceEpochSeconds: Long) {
        snapshot = ConnectionSnapshot(ConnectionPhase.Connected, endpointId, sinceEpochSeconds)
    }

    fun failed(endpointId: String?, error: String) {
        snapshot = ConnectionSnapshot(ConnectionPhase.Error, endpointId, error = error)
    }

    fun stopped(endpointId: String?) {
        snapshot = ConnectionSnapshot(ConnectionPhase.Stopped, endpointId)
    }
}

/** Narrow engine boundary. Engines receive an already compiled configuration
 * and platform runtime hooks; they never see UI types or subscription data. */
interface TransportEngine {
    fun start(request: EngineStartRequest)
    fun stop()
    fun isRunning(): Boolean
}

data class EngineStartRequest(
    val engineConfigJson: String,
    val protectSocket: (Int) -> Boolean,
)
