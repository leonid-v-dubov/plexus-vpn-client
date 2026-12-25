package ing.plexus.vpn.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CountryFlagsTest {
    @Test
    fun matchesLocalizedEndpointTitles() {
        assertEquals(EndpointCountry.Finland, endpointCountryForTitle("Finland"))
        assertEquals(EndpointCountry.Finland, endpointCountryForTitle("Финляндия"))
        assertEquals(EndpointCountry.Finland, endpointCountryForTitle("Finnland"))
        assertEquals(EndpointCountry.Russia, endpointCountryForTitle("Moscow"))
        assertEquals(EndpointCountry.Russia, endpointCountryForTitle("Москва"))
        assertEquals(EndpointCountry.Russia, endpointCountryForTitle("Moskau"))
        assertEquals(EndpointCountry.Germany, endpointCountryForTitle("Plexus Germany · phone"))
        assertEquals(EndpointCountry.Germany, endpointCountryForTitle("Германия"))
        assertEquals(EndpointCountry.Germany, endpointCountryForTitle("Deutschland"))
    }

    @Test
    fun leavesUnknownTitlesWithoutFlag() {
        assertNull(endpointCountryForTitle("Exit 12"))
    }
}
