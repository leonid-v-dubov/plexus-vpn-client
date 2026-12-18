package ing.plexus.vpn.net

/** Pure selection logic behind the tunnel's address-family mirror. The
 * protected sockets that carry the tunnel itself follow the system's default
 * physical network, so the interface shape must mirror that one network's
 * IPv6 capability — not the mere existence of IPv6 on any interface.
 *
 * Android does not expose its network ranking, so the selection mimics the
 * observable parts of it: validated networks win over unvalidated ones (a
 * captive or internet-less Wi-Fi loses to validated cellular, matching how the
 * system actually routes), and within the same validation state the transport
 * preference follows the system's usual ethernet > wifi > cellular ordering.
 * The remaining divergence risk is documented in issue #181: only an active
 * probe of the protected path could remove it entirely. */
object UnderlyingNetworkSelection {

    data class Candidate(
        val validated: Boolean,
        val transport: Transport,
        val hasGlobalIpv6: Boolean,
    )

    enum class Transport(val preference: Int) {
        Ethernet(0),
        Wifi(1),
        Cellular(2),
        Other(3),
    }

    /** True when at least one physical internet-capable network exists. When
     *  nothing is connected the shape question is meaningless: the tunnel dies
     *  on its own evidence and a transition rebuild would only churn. */
    fun hasUsableNetwork(candidates: List<Candidate>): Boolean = candidates.isNotEmpty()

    /** The network the system's default routing — and therefore the tunnel's
     *  protected sockets — would use, or null when nothing usable exists. */
    fun defaultNetwork(candidates: List<Candidate>): Candidate? =
        candidates.minWithOrNull(
            compareByDescending<Candidate> { it.validated }.thenBy { it.transport.preference },
        )

    /** Whether global IPv6 is available on the network protected sockets
     *  actually ride. False when no usable network exists — an IPv4-shaped
     *  interface is the conservative shape because it blackholes nothing that
     *  could otherwise work. */
    fun ipv6AvailableOnProtectedPath(candidates: List<Candidate>): Boolean =
        defaultNetwork(candidates)?.hasGlobalIpv6 == true

    /** True when the live interface shape is stale for the current network
     *  and the tunnel should rebuild. Never rebuilds into emptiness: with no
     *  usable network the mismatch is an artifact of the outage itself. */
    fun shapeMismatchRebuildRequired(
        interfaceIpv6Enabled: Boolean,
        candidates: List<Candidate>,
    ): Boolean =
        hasUsableNetwork(candidates) && ipv6AvailableOnProtectedPath(candidates) != interfaceIpv6Enabled
}
