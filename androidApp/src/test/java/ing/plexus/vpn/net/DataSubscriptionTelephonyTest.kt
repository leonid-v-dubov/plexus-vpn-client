package ing.plexus.vpn.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataSubscriptionTelephonyTest {

    @Test
    fun `reads are pinned to the default data subscription`() {
        var requestedSubscriptionId: Int? = null
        val telephony = DataSubscriptionTelephony(
            defaultDataSubscriptionId = { 1 },
            readsForSubscription = { subscriptionId ->
                requestedSubscriptionId = subscriptionId
                dualSimReads(subscriptionId)
            },
        )

        val identity = telephony.currentIdentity()

        assertEquals(1, requestedSubscriptionId)
        assertEquals("25020", identity.operatorMccMnc)
        assertEquals("ru", identity.networkCountryIso)
        assertEquals("ru", identity.simCountryIso)
    }

    @Test
    fun `switching the data subscription switches operator attribution`() {
        var dataSubscriptionId = 1
        val telephony = DataSubscriptionTelephony(
            defaultDataSubscriptionId = { dataSubscriptionId },
            readsForSubscription = ::dualSimReads,
        )

        val russianDataSim = telephony.currentIdentity()
        dataSubscriptionId = 7
        val roamingGermanDataSim = telephony.currentIdentity()

        assertEquals("25020", russianDataSim.operatorMccMnc)
        assertEquals("ru", russianDataSim.simCountryIso)
        assertEquals("25001", roamingGermanDataSim.operatorMccMnc)
        assertEquals("de", roamingGermanDataSim.simCountryIso)
    }

    @Test
    fun `invalid data subscription ids never fall back to the legacy voice-scoped subscription`() {
        for (invalidId in listOf(-1, DEFAULT_SUBSCRIPTION_SENTINEL)) {
            var readerCalled = false
            val telephony = DataSubscriptionTelephony(
                defaultDataSubscriptionId = { invalidId },
                readsForSubscription = {
                    readerCalled = true
                    null
                },
            )

            val identity = telephony.currentIdentity()

            assertFalse(readerCalled)
            assertNull(identity.operatorMccMnc)
            assertNull(identity.networkCountryIso)
            assertNull(identity.simCountryIso)
        }
    }

    @Test
    fun `reader failures produce unknown identity rather than a crash`() {
        val telephony = DataSubscriptionTelephony(
            defaultDataSubscriptionId = { 1 },
            readsForSubscription = { throw SecurityException("no telephony") },
        )

        val identity = telephony.currentIdentity()

        assertNull(identity.operatorMccMnc)
        assertNull(identity.networkCountryIso)
        assertNull(identity.simCountryIso)
    }

    @Test
    fun `missing reader output produces unknown identity rather than a crash`() {
        val telephony = DataSubscriptionTelephony(
            defaultDataSubscriptionId = { 1 },
            readsForSubscription = { null },
        )

        val identity = telephony.currentIdentity()

        assertNull(identity.operatorMccMnc)
        assertNull(identity.networkCountryIso)
        assertNull(identity.simCountryIso)
    }

    @Test
    fun `subscription lookup failures produce unknown identity rather than a crash`() {
        val telephony = DataSubscriptionTelephony(
            defaultDataSubscriptionId = { throw SecurityException("no subscription access") },
            readsForSubscription = { null },
        )

        val identity = telephony.currentIdentity()

        assertNull(identity.operatorMccMnc)
        assertNull(identity.networkCountryIso)
        assertNull(identity.simCountryIso)
    }

    @Test
    fun `operator normalization accepts only numeric five or six digit plmns`() {
        assertEquals("25020", normalizeOperatorMccMnc(" 25020 "))
        assertEquals("250201", normalizeOperatorMccMnc("250201"))
        assertNull(normalizeOperatorMccMnc("2501"))
        assertNull(normalizeOperatorMccMnc("2502011"))
        assertNull(normalizeOperatorMccMnc("25a20"))
        assertNull(normalizeOperatorMccMnc(""))
        assertNull(normalizeOperatorMccMnc(null))
    }

    @Test
    fun `country normalization is lowercase ascii iso alpha two`() {
        assertEquals("ru", normalizeCountryIso(" RU "))
        assertEquals("de", normalizeCountryIso("de"))
        assertNull(normalizeCountryIso("rus"))
        assertNull(normalizeCountryIso("r"))
        assertNull(normalizeCountryIso("12"))
        assertNull(normalizeCountryIso(""))
        assertNull(normalizeCountryIso(null))
    }

    @Test
    fun `zero is a usable subscription id while negative and sentinel values are not`() {
        assertTrue(isUsableDataSubscriptionId(0))
        assertTrue(isUsableDataSubscriptionId(7))
        assertFalse(isUsableDataSubscriptionId(-1))
        assertFalse(isUsableDataSubscriptionId(DEFAULT_SUBSCRIPTION_SENTINEL))
    }

    private fun dualSimReads(subscriptionId: Int): DataSubscriptionTelephony.SubscriptionReads? = when (subscriptionId) {
        1 -> DataSubscriptionTelephony.SubscriptionReads(
            operatorMccMnc = "25020",
            networkCountryIso = "ru",
            simCountryIso = "ru",
        )
        7 -> DataSubscriptionTelephony.SubscriptionReads(
            operatorMccMnc = "25001",
            networkCountryIso = "ru",
            simCountryIso = "de",
        )
        else -> null
    }
}
