package ing.plexus.vpn.core.control

import ing.plexus.vpn.core.domain.Endpoint
import ing.plexus.vpn.core.domain.EndpointRouteClass
import ing.plexus.vpn.core.domain.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayRebalancePolicyTest {
    private val network = "wifi:test;cc=ru"

    @Test
    fun unchangedRelayInventoryDoesNotForceAReconnect() {
        val before = relay("a1", "relay-a.example", 100) + relay("b1", "relay-b.example", 100)
        val after = before
        val current = after.first { it.server == "relay-b.example" }

        val decision = RelayRebalancePolicy.evaluate(
            beforeEndpoints = before,
            afterEndpoints = after,
            currentEndpointId = current.id,
            networkKey = network,
            tiebreakSalt = "installation-unchanged",
        )

        assertNull(decision, "fail-forward stickiness is not undone when nothing changed server-side")
    }

    @Test
    fun demotedCurrentRelayGetsASoftJitteredMoveToTheHealthySibling() {
        val before = relay("a1", "relay-a.example", 100) + relay("b1", "relay-b.example", 100)
        val after = relay("a1", "relay-a.example", 50) + relay("b1", "relay-b.example", 100)
        val current = after.first { it.server == "relay-a.example" }

        val decision = RelayRebalancePolicy.evaluate(
            beforeEndpoints = before,
            afterEndpoints = after,
            currentEndpointId = current.id,
            networkKey = network,
            tiebreakSalt = "installation-demoted",
        )

        assertNotNull(decision)
        assertEquals(RelayRebalancePolicy.Reason.CurrentRelayDemoted, decision.reason)
        assertEquals("relay-b.example", after.first { it.id == decision.targetEndpointId }.server)
        assertTrue(decision.delayMs in RelayRebalancePolicy.MinDelayMs..RelayRebalancePolicy.MaxDelayMs)
        assertEquals(decision.delayMs, RelayRebalancePolicy.evaluate(
            beforeEndpoints = before,
            afterEndpoints = after,
            currentEndpointId = current.id,
            networkKey = network,
            tiebreakSalt = "installation-demoted",
        )?.delayMs)
    }

    @Test
    fun inventoryExpansionMigratesOnlyInstallationsWhoseRendezvousTargetMoved() {
        val before = relay("a1", "relay-a.example", 100) + relay("b1", "relay-b.example", 100)
        val after = before + relay("c1", "relay-c.example", 100)
        val current = after.first { it.server == "relay-b.example" }

        val decisions = (1..30).map { index ->
            RelayRebalancePolicy.evaluate(
                beforeEndpoints = before,
                afterEndpoints = after,
                currentEndpointId = current.id,
                networkKey = network,
                tiebreakSalt = "installation-$index",
            )
        }

        assertTrue(decisions.any { it?.reason == RelayRebalancePolicy.Reason.RelayInventoryExpanded },
            "some installations must remap onto the new relay")
        assertTrue(decisions.any { it == null },
            "installations whose rendezvous group did not change must not reconnect")
        val expanded = decisions.filterNotNull().first()
        assertEquals("relay-c.example", after.first { it.id == expanded.targetEndpointId }.server)
    }

    @Test
    fun priorityRestorationMigratesOnlyTheRendezvousShareBackToTheRestoredRelay() {
        val before = relay("a1", "relay-a.example", 50) + relay("b1", "relay-b.example", 100)
        val after = relay("a1", "relay-a.example", 100) + relay("b1", "relay-b.example", 100)
        val current = after.first { it.server == "relay-b.example" }

        val decisions = (1..30).map { index ->
            RelayRebalancePolicy.evaluate(
                beforeEndpoints = before,
                afterEndpoints = after,
                currentEndpointId = current.id,
                networkKey = network,
                tiebreakSalt = "installation-$index",
            )
        }

        assertTrue(decisions.any { it?.reason == RelayRebalancePolicy.Reason.RelayPriorityRestored },
            "the rendezvous share assigned to the restored relay must migrate back softly")
        assertTrue(decisions.any { it == null },
            "the rest of the fail-forward fleet stays on the healthy backup")
    }

    @Test
    fun nonRelayCurrentPathsAreNeverPulledIntoARelayRebalance() {
        val before = relay("a1", "relay-a.example", 100) + relay("b1", "relay-b.example", 100)
        val after = relay("a1", "relay-a.example", 50) + relay("b1", "relay-b.example", 100)
        val direct = Endpoint(
            id = "direct",
            title = "Finland",
            protocol = TransportProtocol.VlessReality,
            server = "edge.example",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            routeClass = EndpointRouteClass.Direct,
        )

        val decision = RelayRebalancePolicy.evaluate(
            beforeEndpoints = before + direct,
            afterEndpoints = after + direct,
            currentEndpointId = direct.id,
            networkKey = network,
            tiebreakSalt = "installation-direct",
        )

        assertNull(decision)
    }

    private fun relay(id: String, server: String, priority: Int): List<Endpoint> = listOf(
        Endpoint(
            id = id,
            title = "Finland",
            protocol = TransportProtocol.VlessReality,
            server = server,
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            routeClass = EndpointRouteClass.MskRelay,
            routePriority = priority,
        ),
    )
}
