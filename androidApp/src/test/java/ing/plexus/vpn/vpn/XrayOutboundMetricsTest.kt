package ing.plexus.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XrayOutboundMetricsTest {
    @Test
    fun parsesOutboundCountersByTag() {
        val counters = XrayOutboundMetrics.parse(
            """
            {
              "stats": {
                "outbound": {
                  "proxy": {"uplink": 1200, "downlink": 34000},
                  "direct": {"uplink": 56, "downlink": 78},
                  "blocked": {"uplink": 9, "downlink": 10}
                }
              }
            }
            """.trimIndent(),
        )

        assertEquals(1200L, counters?.proxyUp)
        assertEquals(34000L, counters?.proxyDown)
        assertEquals(56L, counters?.directUp)
        assertEquals(78L, counters?.directDown)
    }

    @Test
    fun missingCountersReadAsZero() {
        val counters = XrayOutboundMetrics.parse(
            """{"stats":{"outbound":{"proxy":{"uplink":12}}}}""",
        )

        assertEquals(12L, counters?.proxyUp)
        assertEquals(0L, counters?.proxyDown)
        assertEquals(0L, counters?.directUp)
        assertEquals(0L, counters?.directDown)
    }

    @Test
    fun malformedPayloadsAreRejected() {
        assertNull(XrayOutboundMetrics.parse("not json"))
        assertNull(XrayOutboundMetrics.parse("{}"))
        assertNull(XrayOutboundMetrics.parse("""{"stats":{"outbound":[]}}"""))
    }
}
