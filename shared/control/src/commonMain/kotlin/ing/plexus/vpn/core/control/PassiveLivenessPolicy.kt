package ing.plexus.vpn.core.control

/** Positive-only passive liveness proof for an established tunnel.
 *
 * The proof input is the downlink byte counter of the proxy outbound — bytes
 * the exit actually sent back — never a transmit-side or interface-level
 * counter. Transmit volume cannot prove anything: in a fully blackholed
 * tunnel the core keeps answering the apps' TCP state machine locally, the
 * kernel keeps retransmitting undeliverable segments, and every retry writes
 * fresh bytes into the void, so any counter that includes the send direction
 * or the local tunnel interface grows forever without a single byte being
 * delivered. Downlink growth is different by construction: it exists only
 * when the remote end of the transport genuinely answers, which is exactly
 * the end-to-end delivery the monitor needs evidence of.
 *
 * The predicate is deliberately positive-only. A missing or flat sample is
 * not evidence of failure — it merely yields the floor to the active probe,
 * which is the authoritative end-to-end check. Counter resets after engine
 * restarts read as a regressing delta and therefore as no-evidence, which is
 * the correct answer for a fresh engine the monitor has not verified yet. */
object PassiveLivenessPolicy {
    fun deliveryProven(
        previousDownlinkBytes: Long?,
        currentDownlinkBytes: Long?,
        thresholdBytes: Long,
    ): Boolean {
        val previous = previousDownlinkBytes ?: return false
        val current = currentDownlinkBytes ?: return false
        return current - previous > thresholdBytes
    }
}
