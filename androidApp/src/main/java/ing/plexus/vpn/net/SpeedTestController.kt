package ing.plexus.vpn.net

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ing.plexus.vpn.vpn.TunnelStateBus
import ing.plexus.vpn.core.control.isTunnelActive
import ing.plexus.vpn.core.control.ConnectionPhase
import ing.plexus.vpn.core.control.ConnectionSnapshot
import ing.plexus.vpn.core.control.EndpointHealthRepository
import ing.plexus.vpn.core.control.ThroughputEvidenceAttribution
import ing.plexus.vpn.core.control.ThroughputMeasurementAttribution
import ing.plexus.vpn.core.control.ThroughputSampleSource
import ing.plexus.vpn.core.domain.SubscriptionSnapshot
import ing.plexus.vpn.ui.SpeedTestRowState
import ing.plexus.vpn.storage.JsonlEndpointHealthStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Per-endpoint throughput measurement state machine, extracted from the
 * activity. Owns the row states, the pending arm that fires the measurement
 * once the tunnel lands on the target endpoint, and the pre-test tunnel
 * restore chain.
 *
 * The controller is Android-free apart from compose state: every side effect
 * it needs (endpoint selection, tunnel stop, consent flow, health journal
 * reload) arrives as a constructor callback, so the restore chaining rules
 * — including the rapid A-then-B switching case — are unit-testable.
 *
 * Restore ownership invariant: a measurement that is still pending or
 * running owns the current tunnel state, so capturing it as the "pre-test"
 * state would chain the wrong restore. Rapid A-then-B switching must restore
 * what the user had before measurement A, not the transient tunnel
 * measurement A created — hence the inherited-restore chain in [start]. */
class SpeedTestController(
    private val scope: CoroutineScope,
    private val networkIdentityProvider: AndroidNetworkIdentityProvider,
    private val healthRepository: EndpointHealthRepository,
    private val healthStore: JsonlEndpointHealthStore,
    private val snapshotProvider: () -> ConnectionSnapshot,
    private val subscriptionProvider: () -> SubscriptionSnapshot?,
    private val baselineMbpsProvider: () -> Double?,
    private val sizeBytesProvider: () -> Long,
    private val sameLogicalExit: (String?, String?) -> Boolean,
    private val selectEndpointPreservingMeasurement: (String) -> Unit,
    private val disclosureAccepted: () -> Boolean,
    private val showDisclosure: () -> Unit,
    private val beginConsent: () -> Unit,
    private val stopTunnel: () -> Unit,
    private val onHealthRecordsChanged: () -> Unit,
) {
    var states by mutableStateOf<Map<String, SpeedTestRowState>>(emptyMap())
        private set

    /** Endpoint whose measurement is armed and waiting for the tunnel to
     * land on it. Read by the consent flow: a pending measurement must not
     * mark the ephemeral connect as deliberate user intent. */
    var pendingEndpointId: String? = null
        private set

    private var pendingObservedReconnect = false
    private var pendingRestore: Restore? = null
    private var activeRestore: Restore? = null
    private var measurementJob: Job? = null

    val measurementActive: Boolean
        get() = states.values.any {
            it is SpeedTestRowState.Connecting || it is SpeedTestRowState.Measuring
        }

    data class Restore(
        val tunnelWasActive: Boolean,
        val selectedEndpointId: String?,
    )

    /** Entry point of a per-endpoint measurement. An already-running tunnel on
     *  this endpoint measures immediately; otherwise the tunnel first (re)connects
     *  to the target and the measurement fires once Connected — the pending arm is
     *  consumed in [onSnapshot]. */
    fun start(endpointId: String) {
        val inheritedRestore = pendingRestore ?: activeRestore
        cancel()
        val snapshot = snapshotProvider()
        val activeHere = snapshot.phase.isTunnelActive() && sameLogicalExit(snapshot.endpointId, endpointId)
        val restore = if (activeHere) {
            null
        } else {
            inheritedRestore ?: Restore(
                tunnelWasActive = snapshot.phase.isTunnelActive(),
                selectedEndpointId = subscriptionProvider()?.selectedEndpointId,
            )
        }
        if (!activeHere && subscriptionProvider()?.selectedEndpointId != endpointId) {
            selectEndpointPreservingMeasurement(endpointId)
        }
        pendingEndpointId = endpointId.takeUnless { activeHere }
        pendingObservedReconnect = false
        pendingRestore = restore
        states = states + (endpointId to SpeedTestRowState.Connecting)
        if (activeHere) {
            run(endpointId, restore = null)
            return
        }
        if (!snapshot.phase.isTunnelActive()) {
            if (!disclosureAccepted()) {
                showDisclosure()
            } else {
                beginConsent()
            }
        }
    }

    /** Consumes the pending arm against a fresh service snapshot. Called from
     *  the tunnel-state listener before the generic UI reactions. */
    fun onSnapshot(serviceSnapshot: ConnectionSnapshot) {
        val pendingId = pendingEndpointId
        if (pendingId != null && serviceSnapshot.phase != ConnectionPhase.Connected && serviceSnapshot.phase != ConnectionPhase.Error) {
            pendingObservedReconnect = true
        }
        if (pendingId != null && serviceSnapshot.phase == ConnectionPhase.Connected) {
            if (sameLogicalExit(serviceSnapshot.endpointId, pendingId)) {
                val restore = pendingRestore
                clearPending()
                run(pendingId, restore)
            } else if (pendingObservedReconnect) {
                val restore = pendingRestore
                clearPending()
                states = states + (pendingId to SpeedTestRowState.Failed)
                restoreTunnel(restore)
            }
        }
        if (serviceSnapshot.phase == ConnectionPhase.Error) {
            pendingEndpointId?.let { failedId ->
                val restore = pendingRestore
                clearPending()
                states = states + (failedId to SpeedTestRowState.Failed)
                // The measurement never started, but selecting its endpoint may
                // already have torn down the tunnel the user had — put it back.
                restoreTunnel(restore)
            }
        }
    }

    /** The user dismissed the connect disclosure: the armed measurement dies
     *  with the connect intent it rode on. */
    fun onDisclosureDismissed() {
        pendingEndpointId?.let { endpointId ->
            clearPending()
            states = states + (endpointId to SpeedTestRowState.Failed)
        }
    }

    private fun clearPending() {
        pendingEndpointId = null
        pendingObservedReconnect = false
        pendingRestore = null
    }

    private fun run(endpointId: String, restore: Restore?) {
        measurementJob?.cancel()
        activeRestore = restore
        val snapshot = snapshotProvider()
        val evidenceStart = ThroughputEvidenceAttribution.beginSpeedTest(
            activeEndpointId = snapshot.endpointId,
            networkKey = networkIdentityProvider.currentNetworkKey(),
            tunnelActive = snapshot.phase.isTunnelActive(),
        )
        TunnelStateBus.explicitThroughputMeasurementActive = true
        measurementJob = scope.launch {
            val job = coroutineContext.job
            try {
                val baselineMbps = baselineMbpsProvider()
                states = states + (endpointId to SpeedTestRowState.Measuring(0f, baselineMbps = baselineMbps))
                val result = runCatching {
                    val sizeBytes = sizeBytesProvider()
                    val warmupBytes = (sizeBytes / 4).coerceAtMost(WarmupCapBytes)
                    TunnelSpeedTester.measure(sizeBytes - warmupBytes, warmupBytes = warmupBytes) { progress, liveMbps ->
                        states = states + (endpointId to SpeedTestRowState.Measuring(progress, liveMbps, baselineMbps))
                    }
                }
                if (!coroutineContext.isActive) return@launch
                states = states + (endpointId to result.fold(
                    onSuccess = { measurement ->
                        recordEvidence(evidenceStart, measurement)
                        SpeedTestRowState.Result(measurement.mbps, baselineMbps)
                    },
                    onFailure = { SpeedTestRowState.Failed },
                ))
            } finally {
                if (measurementJob == job) {
                    measurementJob = null
                    activeRestore = null
                    TunnelStateBus.explicitThroughputMeasurementActive = false
                    restoreTunnel(restore)
                }
            }
        }
    }

    private fun recordEvidence(
        evidenceStart: ThroughputMeasurementAttribution?,
        measurement: TunnelSpeedTester.Result,
    ) {
        val networkKey = networkIdentityProvider.currentNetworkKey()
        val snapshot = snapshotProvider()
        val attribution = ThroughputEvidenceAttribution.completeSpeedTest(
            start = evidenceStart,
            activeEndpointId = snapshot.endpointId,
            networkKey = networkKey,
            tunnelActive = snapshot.phase.isTunnelActive(),
        ) ?: return
        val siblingIds = ThroughputEvidenceAttribution.siblingEndpointIds(
            subscriptionProvider()?.endpoints.orEmpty(),
            attribution.endpointId,
        ) ?: return
        healthRepository.recordThroughputSample(
            endpointId = attribution.endpointId,
            networkKey = attribution.networkKey,
            bytes = measurement.bytes,
            durationMs = measurement.elapsedMs,
            source = ThroughputSampleSource.ExplicitSpeedTest,
            siblingEndpointIds = siblingIds,
            baselineReferenceMbps = baselineMbpsProvider(),
        )
        onHealthRecordsChanged()
    }

    private fun restoreTunnel(restore: Restore?) {
        restore ?: return
        if (!restore.tunnelWasActive) {
            stopTunnel()
            return
        }
        val selectedBefore = restore.selectedEndpointId ?: return
        val subscription = subscriptionProvider()
        if (subscription?.selectedEndpointId != selectedBefore || snapshotProvider().endpointId != selectedBefore) {
            selectEndpointPreservingMeasurement(selectedBefore)
        }
    }

    /** Cancels any pending or running measurement. An interrupted measurement
     *  keeps its last live value as the row's result instead of being thrown
     *  away entirely: the live figure is a cumulative average over the bytes
     *  actually transferred (warmup excluded), so it is an honest — merely
     *  shorter — measurement. Only rows cancelled before their first live
     *  value (or while still connecting) fall back to idle. */
    fun cancel() {
        measurementJob?.cancel()
        measurementJob = null
        TunnelStateBus.explicitThroughputMeasurementActive = false
        clearPending()
        activeRestore = null
        states = states.mapValues { (_, state) ->
            val measuring = state as? SpeedTestRowState.Measuring
            val measuredMbps = measuring?.mbps
            when {
                measuring != null && measuredMbps != null ->
                    SpeedTestRowState.Result(measuredMbps, measuring.baselineMbps)
                state is SpeedTestRowState.Connecting || state is SpeedTestRowState.Measuring ->
                    SpeedTestRowState.Idle
                else -> state
            }
        }
    }

    companion object {
        const val WarmupCapBytes = 1L * 1024 * 1024
    }
}
