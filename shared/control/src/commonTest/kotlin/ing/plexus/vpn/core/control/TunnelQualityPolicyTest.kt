package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals

class TunnelQualityPolicyTest {
    @Test
    fun fastProbeIsHealthy() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Healthy,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 400,
                connectBaselineLatencyMs = 300,
                directReferenceLatencyMs = null,
            ),
        )
    }

    @Test
    fun absoluteFloorKeepsModerateLatencyInconclusive() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Inconclusive,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 2_400,
                connectBaselineLatencyMs = null,
                directReferenceLatencyMs = 300,
            ),
        )
    }

    @Test
    fun missingBaselineUsesAbsoluteFloor() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Degraded,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 2_600,
                connectBaselineLatencyMs = null,
                directReferenceLatencyMs = 300,
            ),
        )
    }

    @Test
    fun freshConnectBaselineRaisesTheDegradationThreshold() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Inconclusive,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 2_600,
                connectBaselineLatencyMs = 700,
                directReferenceLatencyMs = 300,
            ),
        )
        assertEquals(
            TunnelQualityPolicy.Verdict.Degraded,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 2_900,
                connectBaselineLatencyMs = 700,
                directReferenceLatencyMs = 300,
            ),
        )
    }

    @Test
    fun comparablySlowPhysicalNetworkVetoesRouteBlame() {
        assertEquals(
            TunnelQualityPolicy.Verdict.NetworkLimited,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 2_600,
                connectBaselineLatencyMs = 300,
                directReferenceLatencyMs = 1_500,
            ),
        )
    }

    @Test
    fun missingPhysicalReferenceDoesNotBlameTheRoute() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Inconclusive,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 20_000,
                connectBaselineLatencyMs = 300,
                directReferenceLatencyMs = null,
            ),
        )
    }

    @Test
    fun healthyResetHasHysteresisBelowTheDegradationFloor() {
        assertEquals(
            TunnelQualityPolicy.Verdict.Healthy,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 1_100,
                connectBaselineLatencyMs = 500,
                directReferenceLatencyMs = null,
            ),
        )
        assertEquals(
            TunnelQualityPolicy.Verdict.Inconclusive,
            TunnelQualityPolicy.evaluate(
                probeLatencyMs = 1_300,
                connectBaselineLatencyMs = 500,
                directReferenceLatencyMs = null,
            ),
        )
    }

    @Test
    fun degradedEvidenceRequiresTwoSamplesInsideTheEpisodeWindow() {
        val first = TunnelQualityPolicy.nextEvidence(
            TunnelQualityPolicy.EvidenceState(),
            TunnelQualityPolicy.Verdict.Degraded,
            nowMs = 1_000,
        )
        assertEquals(1, first.degradedCount)
        assertEquals(true, first.confirmationProbePending)

        val second = TunnelQualityPolicy.nextEvidence(
            first,
            TunnelQualityPolicy.Verdict.Degraded,
            nowMs = 2_000,
        )
        assertEquals(2, second.degradedCount)
        assertEquals(false, second.confirmationProbePending)
    }

    @Test
    fun fieldEvidenceLatencyPatternEscalatesOnTheSecondSample() {
        val firstVerdict = TunnelQualityPolicy.evaluate(
            probeLatencyMs = 20_693,
            connectBaselineLatencyMs = 425,
            directReferenceLatencyMs = 180,
        )
        val first = TunnelQualityPolicy.nextEvidence(
            TunnelQualityPolicy.EvidenceState(),
            firstVerdict,
            nowMs = 1_000,
        )
        val secondVerdict = TunnelQualityPolicy.evaluate(
            probeLatencyMs = 49_870,
            connectBaselineLatencyMs = 425,
            directReferenceLatencyMs = 180,
        )
        val second = TunnelQualityPolicy.nextEvidence(first, secondVerdict, nowMs = 61_000)

        assertEquals(TunnelQualityPolicy.Verdict.Degraded, firstVerdict)
        assertEquals(TunnelQualityPolicy.Verdict.Degraded, secondVerdict)
        assertEquals(TunnelQualityPolicy.RequiredDegradedEvidence, second.degradedCount)
    }

    @Test
    fun healthyOrNetworkLimitedEvidenceResetsTheEpisode() {
        val degraded = TunnelQualityPolicy.EvidenceState(
            degradedCount = 1,
            lastDegradedAtMs = 1_000,
            confirmationProbePending = true,
        )

        assertEquals(
            TunnelQualityPolicy.EvidenceState(),
            TunnelQualityPolicy.nextEvidence(degraded, TunnelQualityPolicy.Verdict.Healthy, nowMs = 2_000),
        )
        assertEquals(
            TunnelQualityPolicy.EvidenceState(),
            TunnelQualityPolicy.nextEvidence(degraded, TunnelQualityPolicy.Verdict.NetworkLimited, nowMs = 2_000),
        )
    }

    @Test
    fun inconclusiveEvidenceDoesNotExtendAStaleEpisode() {
        val degraded = TunnelQualityPolicy.EvidenceState(
            degradedCount = 1,
            lastDegradedAtMs = 1_000,
            confirmationProbePending = false,
        )
        val fresh = TunnelQualityPolicy.nextEvidence(
            degraded,
            TunnelQualityPolicy.Verdict.Inconclusive,
            nowMs = 2_000,
        )
        assertEquals(1, fresh.degradedCount)

        val stale = TunnelQualityPolicy.nextEvidence(
            degraded,
            TunnelQualityPolicy.Verdict.Inconclusive,
            nowMs = 1_000 + TunnelQualityPolicy.EvidenceWindowMs + 1,
        )
        assertEquals(TunnelQualityPolicy.EvidenceState(), stale)
    }
}
