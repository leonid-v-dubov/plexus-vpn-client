package ing.plexus.vpn.telemetry

import ing.plexus.vpn.FakeAndroidContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class AvailabilityQueueTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun connectEvent(measuredAt: String, operator: String? = "25001"): AvailabilityEvent =
        AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            kind = AvailabilityEvent.KindConnect,
            measuredAt = measuredAt,
            network = AvailabilityNetwork(type = "cellular", country = "ru", operatorMccMnc = operator, roaming = false),
            route = AvailabilityRoute(protocol = "vless-reality", routeClass = "direct"),
            connect = AvailabilityConnect(success = true),
        )

    private fun heartbeatTemplate(measuredAt: String, operator: String? = "25001"): AvailabilityEvent =
        AvailabilityEvent(
            id = UUID.randomUUID().toString(),
            kind = AvailabilityEvent.KindHeartbeat,
            measuredAt = measuredAt,
            network = AvailabilityNetwork(type = "cellular", country = "ru", operatorMccMnc = operator, roaming = false),
            route = AvailabilityRoute(protocol = "vless-reality", routeClass = "direct"),
        )

    @Test
    fun `appended events come back in order`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val first = connectEvent("2026-12-15T20:00:00Z")
        val second = connectEvent("2026-12-15T20:01:00Z")
        queue.append(first)
        queue.append(second)

        val pending = queue.pending()
        assertEquals(listOf(first.id, second.id), pending.map { it.id })
    }

    @Test
    fun `heartbeat ticks merge into one bucket row per cohort`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val template = heartbeatTemplate("2026-12-15T20:00:00Z")

        queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyOk)
        queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyOk)
        queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.TrafficProven)
        queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailed)

        val pending = queue.pending()
        assertEquals(1, pending.size)
        val heartbeat = pending[0].heartbeat!!
        assertEquals(2, heartbeat.verifyOk)
        assertEquals(1, heartbeat.trafficProven)
        assertEquals(1, heartbeat.verifyFailed)
    }

    @Test
    fun `heartbeats of different cohorts never merge`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        queue.incrementHeartbeat(heartbeatTemplate("2026-12-15T20:00:00Z", operator = "25001"),
            AvailabilityQueue.HeartbeatCounter.VerifyOk)
        queue.incrementHeartbeat(heartbeatTemplate("2026-12-15T20:00:00Z", operator = "25002"),
            AvailabilityQueue.HeartbeatCounter.VerifyOk)
        queue.incrementHeartbeat(heartbeatTemplate("2026-12-15T20:15:00Z", operator = "25001"),
            AvailabilityQueue.HeartbeatCounter.VerifyOk)

        assertEquals(3, queue.pending().size)
    }

    @Test
    fun `markUploaded removes exactly the delivered ids`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val keep = connectEvent("2026-12-15T20:00:00Z")
        val drop = connectEvent("2026-12-15T20:01:00Z")
        queue.append(keep)
        queue.append(drop)

        queue.markUploaded(setOf(drop.id))

        assertEquals(listOf(keep.id), queue.pending().map { it.id })
    }

    @Test
    fun `failed uploads increment attempts and sticky the blocked-online evidence`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val event = connectEvent("2026-12-15T20:00:00Z")
        queue.append(event)

        queue.markUploadFailed(setOf(event.id), onlineValidated = false)
        queue.markUploadFailed(setOf(event.id), onlineValidated = true)

        val stored = queue.pending().single()
        // Events are born with one pending attempt; two failures make three.
        assertEquals(3, stored.delivery.uploadAttempts)
        assertTrue(stored.delivery.blockedWhileOnline)
    }

    @Test
    fun `blocked-online never unsticks once recorded`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val event = connectEvent("2026-12-15T20:00:00Z")
        queue.append(event)

        queue.markUploadFailed(setOf(event.id), onlineValidated = true)
        queue.markUploadFailed(setOf(event.id), onlineValidated = false)

        assertTrue(queue.pending().single().delivery.blockedWhileOnline)
    }

    @Test
    fun `events older than thirty days are pruned instead of uploaded`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val ancient = connectEvent(Instant.now().minus(31, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MINUTES).toString())
        val fresh = connectEvent(Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MINUTES).toString())
        queue.append(ancient)
        queue.append(fresh)

        assertEquals(listOf(fresh.id), queue.pending().map { it.id })
    }

    @Test
    fun `queue stays bounded and keeps the newest evidence`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val first = connectEvent("2026-12-15T20:00:00Z")
        queue.append(first)
        repeat(410) {
            queue.append(connectEvent("2026-12-15T21:%02d:00Z".format(it % 60), operator = "2500${it % 10}"))
        }

        val pending = queue.pending()
        assertEquals(400, pending.size)
        assertFalse(pending.any { it.id == first.id })
    }

    @Test
    fun `clear wipes everything`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        queue.append(connectEvent("2026-12-15T20:00:00Z"))
        queue.clear()
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `duration totals merge inside one heartbeat bucket`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val template = heartbeatTemplate("2026-12-15T20:00:00Z")

        queue.addHeartbeatDurations(template, verifiedSeconds = 20)
        queue.addHeartbeatDurations(template, verifiedSeconds = 7, degradedSeconds = 3)
        queue.addHeartbeatDurations(template, outageSeconds = 5)

        val heartbeat = queue.pending().single().heartbeat!!
        assertEquals(27, heartbeat.verifiedSeconds)
        assertEquals(3, heartbeat.degradedSeconds)
        assertEquals(5, heartbeat.outageSeconds)
    }

    @Test
    fun `baseline classification backfills a pending connect event`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val event = connectEvent("2026-12-15T20:00:00Z")
        queue.append(event)

        queue.updateConnectInternetState(event.id, "none")

        assertEquals("none", queue.pending().single().connect!!.internetState)
    }


    @Test
    fun `late baseline correction never recreates an uploaded heartbeat bucket`() {
        val queue = AvailabilityQueue(FakeAndroidContext(temporaryFolder.newFolder()))
        val template = heartbeatTemplate("2026-12-15T20:00:00Z")

        assertFalse(queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedNoInternet))

        queue.incrementHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailed)
        assertTrue(queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedNoInternet))
        assertEquals(1, queue.pending().single().heartbeat!!.verifyFailedNoInternet)

        queue.markUploaded(setOf(queue.pending().single().id))
        assertFalse(queue.incrementExistingHeartbeat(template, AvailabilityQueue.HeartbeatCounter.VerifyFailedNoInternet))
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun `corrupt queue content degrades to an empty queue`() {
        val folder = temporaryFolder.newFolder()
        java.io.File(folder, "availability-queue.jsonl").writeText("not json at all\n{\"broken\":true}\n")
        val queue = AvailabilityQueue(FakeAndroidContext(folder))
        assertTrue(queue.pending().isEmpty())
    }
}
