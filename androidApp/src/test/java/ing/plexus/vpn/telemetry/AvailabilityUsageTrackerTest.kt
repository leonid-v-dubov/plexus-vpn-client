package ing.plexus.vpn.telemetry

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class AvailabilityUsageTrackerTest {
    private data class Emission(
        val template: AvailabilityEvent,
        val verifiedSeconds: Int,
        val degradedSeconds: Int,
        val outageSeconds: Int,
    )

    private val network = AvailabilityNetwork(type = "wifi", country = "ru", operatorMccMnc = null, roaming = false)
    private val direct = AvailabilityRoute(protocol = "vless-reality", routeClass = "direct")
    private val relay = AvailabilityRoute(protocol = "vless-reality", routeClass = "msk-relay")

    private fun fixture(start: String): Triple<AvailabilityUsageTracker, MutableList<Emission>, (Long) -> Unit> {
        var nowMs = Instant.parse(start).toEpochMilli()
        val emissions = mutableListOf<Emission>()
        val tracker = AvailabilityUsageTracker(nowMs = { nowMs }) { template, verified, degraded, outage ->
            emissions += Emission(template, verified, degraded, outage)
        }
        return Triple(tracker, emissions) { deltaMs -> nowMs += deltaMs }
    }

    @Test
    fun `a quickly retried connect costs only its actual outage seconds`() {
        val (tracker, emissions, advance) = fixture("2026-12-18T09:00:00Z")

        tracker.connectStarted(direct, network)
        advance(1_000)
        tracker.connectSucceeded(direct, network)
        advance(1_000)
        tracker.end()

        assertEquals(1, emissions.sumOf { it.outageSeconds })
        assertEquals(1, emissions.sumOf { it.verifiedSeconds })
    }

    @Test
    fun `endpoint failover remains one continuous outage until intent ends`() {
        val (tracker, emissions, advance) = fixture("2026-12-18T09:00:00Z")

        tracker.connectStarted(direct, network)
        advance(10_000)
        tracker.connectFailed(true, direct, network)
        tracker.connectStarted(relay, network)
        advance(5_000)
        tracker.connectFailed(false, relay, network)

        assertEquals(15, emissions.sumOf { it.outageSeconds })
        assertEquals(10, emissions.filter { it.template.route.routeClass == "direct" }.sumOf { it.outageSeconds })
        assertEquals(5, emissions.filter { it.template.route.routeClass == "msk-relay" }.sumOf { it.outageSeconds })
    }

    @Test
    fun `degraded and verified time follow passive tunnel evidence`() {
        val (tracker, emissions, advance) = fixture("2026-12-18T09:00:00Z")

        tracker.passiveVerified(relay, network)
        advance(60_000)
        tracker.passiveFailed(relay, network)
        advance(20_000)
        tracker.passiveVerified(relay, network)
        advance(5_000)
        tracker.end()

        assertEquals(65, emissions.sumOf { it.verifiedSeconds })
        assertEquals(20, emissions.sumOf { it.degradedSeconds })
        assertEquals(0, emissions.sumOf { it.outageSeconds })
    }

    @Test
    fun `elapsed time is split across coarse wall clock buckets`() {
        val boundary = Instant.parse("2026-12-18T09:15:00Z").toEpochMilli()
        val start = Instant.ofEpochMilli(boundary - 5_000).toString()
        val (tracker, emissions, advance) = fixture(start)

        tracker.passiveVerified(relay, network)
        advance(15_000)
        tracker.end()

        val byBucket = emissions.groupingBy { it.template.measuredAt }.fold(0) { sum, emission ->
            sum + emission.verifiedSeconds
        }
        assertEquals(2, byBucket.size)
        assertEquals(listOf(5, 10), emissions.map { it.verifiedSeconds })
    }

    @Test
    fun `a dead internet baseline stops the availability clock`() {
        val (tracker, emissions, advance) = fixture("2026-12-18T09:00:00Z")

        tracker.connectStarted(direct, network)
        advance(10_000)
        tracker.internetUnavailable()
        advance(100_000)
        tracker.end()

        assertEquals(10, emissions.sumOf { it.outageSeconds })
    }
}
