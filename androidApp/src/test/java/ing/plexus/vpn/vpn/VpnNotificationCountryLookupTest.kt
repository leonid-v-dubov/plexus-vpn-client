package ing.plexus.vpn.vpn

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpnNotificationCountryLookupTest {
    @Test
    fun knownEndpointTitlesResolveToCountryCodes() {
        assertEquals("fi", VpnNotificationCountryLookup.isoCountryCode("Finland"))
        assertEquals("fi", VpnNotificationCountryLookup.isoCountryCode("Финляндия"))
        assertEquals("fi", VpnNotificationCountryLookup.isoCountryCode("Helsinki"))
        assertEquals("ru", VpnNotificationCountryLookup.isoCountryCode("Moscow"))
        assertEquals("ru", VpnNotificationCountryLookup.isoCountryCode("Moskau"))
        assertEquals("ru", VpnNotificationCountryLookup.isoCountryCode("Россия"))
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Frankfurt"))
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Франкфурт"))
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Nuremberg"))
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Nürnberg"))
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Нюрнберг"))
    }

    @Test
    fun localizedCountryNamesResolveForFutureEndpointTitles() {
        assertEquals("de", VpnNotificationCountryLookup.isoCountryCode("Germany 2"))
        assertEquals("nl", VpnNotificationCountryLookup.isoCountryCode("Niederlande"))
    }

    @Test
    fun opaqueEndpointNamesDoNotInventACountry() {
        assertNull(VpnNotificationCountryLookup.isoCountryCode("relay-a"))
        assertNull(VpnNotificationCountryLookup.isoCountryCode(null))
    }

    @Test
    fun countryNamesAndFlagsRenderFromIsoCodes() {
        assertEquals("Finland", VpnNotificationCountryLookup.displayCountry("fi", Locale.ENGLISH))
        assertEquals("🇫🇮", VpnNotificationFormat.flagEmoji("fi"))
        assertEquals("00:02:03", VpnNotificationFormat.duration(123L))
        assertEquals("1.5 MB/s", VpnNotificationFormat.bytesPerSecond(1_500_000L, Locale.ENGLISH))
    }
}
