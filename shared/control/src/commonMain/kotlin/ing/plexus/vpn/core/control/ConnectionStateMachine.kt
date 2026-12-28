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

/** Phases in which the tunnel interface is up or being established — traffic
 *  is or imminently will be routed through it. Used by both the service and
 *  the UI to decide reconnect semantics, so it lives on the phase itself
 *  rather than as a private helper in any one consumer. */
fun ConnectionPhase.isTunnelActive(): Boolean = when (this) {
    ConnectionPhase.Connecting,
    ConnectionPhase.Connected,
    ConnectionPhase.Degraded,
    ConnectionPhase.Reconnecting,
    ConnectionPhase.Selecting,
    -> true
    else -> false
}

data class ConnectionSnapshot(
    val phase: ConnectionPhase = ConnectionPhase.Idle,
    val endpointId: String? = null,
    val sinceEpochSeconds: Long? = null,
    val error: String? = null,
    val endpointTitle: String? = null,
    val detail: String? = null,
    val failureClass: ConnectFailureClass? = null,
    val attemptNumber: Int = 0,
    val maxAttempts: Int = 0,
)

class ConnectionStateMachine(
    var snapshot: ConnectionSnapshot = ConnectionSnapshot(),
) {
    fun selecting(endpointId: String, endpointTitle: String? = null, detail: String? = null) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Selecting,
            endpointId = endpointId,
            endpointTitle = endpointTitle,
            detail = detail,
        )
    }

    fun connecting(
        endpointId: String,
        endpointTitle: String? = null,
        detail: String? = null,
        attemptNumber: Int = 0,
        maxAttempts: Int = 0,
    ) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Connecting,
            endpointId = endpointId,
            endpointTitle = endpointTitle,
            detail = detail,
            attemptNumber = attemptNumber,
            maxAttempts = maxAttempts,
        )
    }

    fun connected(endpointId: String, sinceEpochSeconds: Long, endpointTitle: String? = null, detail: String? = null) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Connected,
            endpointId = endpointId,
            sinceEpochSeconds = sinceEpochSeconds,
            endpointTitle = endpointTitle,
            detail = detail,
        )
    }

    fun degraded(endpointId: String, endpointTitle: String? = null, detail: String? = null) {
        snapshot = snapshot.copy(
            phase = ConnectionPhase.Degraded,
            endpointId = endpointId,
            endpointTitle = endpointTitle,
            detail = detail,
            error = null,
            failureClass = null,
        )
    }

    fun reconnecting(
        endpointId: String?,
        endpointTitle: String? = null,
        detail: String? = null,
        attemptNumber: Int = 0,
        maxAttempts: Int = 0,
    ) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Reconnecting,
            endpointId = endpointId,
            endpointTitle = endpointTitle,
            detail = detail,
            attemptNumber = attemptNumber,
            maxAttempts = maxAttempts,
        )
    }

    fun failed(
        endpointId: String?,
        error: String,
        endpointTitle: String? = null,
        failureClass: ConnectFailureClass? = null,
        detail: String? = null,
    ) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Error,
            endpointId = endpointId,
            error = error,
            endpointTitle = endpointTitle,
            failureClass = failureClass,
            detail = detail,
        )
    }

    fun stopped(endpointId: String?, endpointTitle: String? = null) {
        snapshot = ConnectionSnapshot(
            phase = ConnectionPhase.Stopped,
            endpointId = endpointId,
            endpointTitle = endpointTitle,
        )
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
    /** Probe-selected bootstrap resolver for the engine's own direct-path
     * resolution, or null to keep the engine adapter's historical default.
     * Selection never worsens connectivity: a null here means the network
     * filtered every candidate and the default is as good as anything. */
    val bootstrapDnsServer: String? = null,
    /** Monotonic connect-owner generation. A wedged connect may finish its
     * teardown only after a replacement connect has already started; engine
     * adapters use this to keep that late teardown from stopping the newer
     * engine. Zero is the unscoped default for tests/platform adapters that
     * do not overlap generations. */
    val ownerGeneration: Long = 0,
)
