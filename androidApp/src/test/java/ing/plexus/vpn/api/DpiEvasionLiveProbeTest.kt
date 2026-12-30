package ing.plexus.vpn.api

import org.junit.Assert.assertTrue
import org.junit.Test

/** Live-network probe: drives the DPI-evading transport against the real
 * mirror endpoint. Validates the whole chain — SSLEngine correctness, strict
 * LE certificate validation, the hand-rolled HTTP exchange — against reality
 * rather than a loopback mock. Requires network access; run explicitly with
 * --tests when validating, it is not part of the offline suite contract. */
class DpiEvasionLiveProbeTest {

    @Test
    fun liveMirrorRoundTrip() {
        // /api/vpn/account unauthenticated returns 401 fast — a 401 proves
        // the full TLS+HTTP chain works; success is defined as reaching the
        // server at all (any non-zero HTTP code).
        val transport = DpiEvadingSubscriptionTransport(fragmentDelayMs = 4)
        val result = transport.GET(
            "https://ru.vpn.plexus.ing/api/vpn/account",
            "application/json",
        )
        println("live probe result: $result")
        val text = result.toString()
        assertTrue(
            "expected either a successful response or an HTTP-status failure (both prove the chain); got $result",
            text.startsWith("Success") || text.contains("Http"),
        )
    }
}
