package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PassiveLivenessPolicyTest {

    @Test
    fun growthBeyondThresholdProvesDelivery() {
        assertTrue(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 1_000_000L,
                currentDownlinkBytes = 1_000_000L + Threshold + 1,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun growthExactlyAtThresholdDoesNotProve() {
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 1_000_000L,
                currentDownlinkBytes = 1_000_000L + Threshold,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun growthBelowThresholdDoesNotProve() {
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 1_000_000L,
                currentDownlinkBytes = 1_000_000L + Threshold - 1,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun flatCountersNeverProve() {
        // The blackhole signature: nothing comes back from the exit, so the
        // downlink counter does not move no matter how much the apps retry.
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 5_000_000L,
                currentDownlinkBytes = 5_000_000L,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun missingBaselineNeverProves() {
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = null,
                currentDownlinkBytes = 10_000_000L,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun missingCurrentSampleNeverProves() {
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 1_000L,
                currentDownlinkBytes = null,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun counterResetRegressionNeverProves() {
        // Engine restarts zero the cumulative counters; a regressing delta
        // must read as no-evidence, never as negative proof either way.
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 9_000_000L,
                currentDownlinkBytes = 12L,
                thresholdBytes = Threshold,
            ),
        )
    }

    @Test
    fun smallNoiseBelowThresholdNeverProves() {
        // A single monitor probe answer is hundreds of bytes; the threshold
        // exists exactly so the loop's own probe traffic cannot self-prove.
        assertFalse(
            PassiveLivenessPolicy.deliveryProven(
                previousDownlinkBytes = 100L,
                currentDownlinkBytes = 100L + 2_048L,
                thresholdBytes = Threshold,
            ),
        )
    }

    private companion object {
        const val Threshold = 32_768L
    }
}
