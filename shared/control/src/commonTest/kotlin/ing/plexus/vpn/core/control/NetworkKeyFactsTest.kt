package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NetworkKeyFactsTest {
    @Test
    fun parsesEveryPlatformTransportShape() {
        val cases = listOf(
            "wifi:0123456789abcdef;cc=ru" to NetworkTransport.Wifi,
            "cellular:0123456789ab;cc=de" to NetworkTransport.Cellular,
            "ethernet;cc=ru" to NetworkTransport.Ethernet,
            "other;cc=ru" to NetworkTransport.Other,
            "offline" to NetworkTransport.Offline,
            "unknown" to NetworkTransport.Unknown,
        )
        for ((raw, transport) in cases) {
            assertEquals(transport, NetworkKeyFacts.parse(raw).transport, raw)
            assertEquals(raw, NetworkKeyFacts.parse(raw).raw)
        }
    }

    @Test
    fun parsesCountryWithTheLegacyInlineRegexSemantics() {
        assertEquals("ru", NetworkKeyFacts.parse("wifi:test;cc=ru").country)
        assertEquals("de", NetworkKeyFacts.parse("cellular:test;cc=de;cc=ru").country)
        assertEquals("ru", NetworkKeyFacts.parse("wifi:test;cc=ru;trailing=yes").country)
        assertNull(NetworkKeyFacts.parse("wifi:test").country)
        assertNull(NetworkKeyFacts.parse("wifi:test;cc=RU").country)
        assertNull(NetworkKeyFacts.parse("wifi:test;cc=rus").country)
        assertNull(NetworkKeyFacts.parse("wifi:test;cc=r").country)
    }

    @Test
    fun unrecognizedKeysKeepCountryButHaveNoTransportMeaning() {
        val facts = NetworkKeyFacts.parse("vpn-or-test-double;cc=ru")
        assertEquals(NetworkTransport.Unrecognized, facts.transport)
        assertEquals("ru", facts.country)
    }
}
