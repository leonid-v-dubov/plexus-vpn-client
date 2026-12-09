package ing.plexus.vpn.ui

import kotlin.test.Test
import kotlin.test.assertTrue

class CountryBypassPresetsTest {
    @Test
    fun presetPackagesArePlausibleAndroidPackageNames() {
        val pattern = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$", RegexOption.IGNORE_CASE)
        assertTrue(CountryBypassPresets.russiaPackages.isNotEmpty())
        CountryBypassPresets.russiaPackages.forEach { packageName ->
            assertTrue(pattern.matches(packageName), "invalid package name: $packageName")
        }
    }

    @Test
    fun germanyCatalogIsVerifiedAndResolvable() {
        val pattern = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$", RegexOption.IGNORE_CASE)
        assertTrue(CountryBypassPresets.germanyPackages.size >= 10)
        CountryBypassPresets.germanyPackages.forEach { packageName ->
            assertTrue(pattern.matches(packageName), "invalid package name: $packageName")
        }
        assertTrue(CountryBypassPresets.catalogFor("de") == CountryBypassPresets.germanyPackages)
        assertTrue(CountryBypassPresets.catalogFor("fr") == null)
        assertTrue(CountryBypassPresets.catalogFor(null) == null)
    }

    @Test
    fun shippedDefaultResolvesToTheNetworkCountryCatalog() {
        val shipped = CountryBypassPresets.shippedServerDomainDefaults.first().split(",")

        val inRussia = CountryBypassPresets.effectiveDomainBypass(shipped, "ru")
        val inGermany = CountryBypassPresets.effectiveDomainBypass(shipped, "de")

        assertTrue("ru" in inRussia)
        assertTrue("alfabank.com" in CountryBypassPresets.effectiveDomainBypass(
            CountryBypassPresets.shippedServerDomainDefaults.last().split(","), "ru"))
        assertTrue("de" in inGermany)
        assertTrue("ru" !in inGermany, "a german network must not bypass russian domains")
        assertTrue("vk.com" !in inGermany)
    }

    @Test
    fun unknownOrUncataloguedCountryBypassesNothing() {
        val shipped = CountryBypassPresets.shippedServerDomainDefaults.last().split(",")

        assertTrue(CountryBypassPresets.effectiveDomainBypass(shipped, null).isEmpty(),
            "an unknown country must not silently inherit the russian rules")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(shipped, "fr").isEmpty())
    }

    @Test
    fun handEditedOrClearedServerListIsManualControl() {
        val edited = listOf("ru", "example.com")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(edited, "de") == edited,
            "a hand-edited list applies verbatim even abroad")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(emptyList(), "ru").isEmpty(),
            "a deliberately cleared list stays cleared")
    }

    @Test
    fun disabledToggleSuppressesOnlyTheAutomaticCatalog() {
        val shipped = CountryBypassPresets.shippedServerDomainDefaults.last().split(",")
        val edited = listOf("ru", "example.com")

        assertTrue(CountryBypassPresets.effectiveDomainBypass(shipped, "ru", domainsEnabled = false).isEmpty(),
            "the privacy-conscious user gets no automatic bypass at all")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(shipped, "de", domainsEnabled = false).isEmpty())
        assertTrue(CountryBypassPresets.effectiveDomainBypass(edited, "de", domainsEnabled = false) == edited,
            "a hand-edited list is manual control the toggle does not override")
    }
    @Test
    fun v2DefaultPeerResolvesTheSubscriptionCatalogForItsCountry() {
        val v2 = ing.plexus.vpn.core.domain.BypassCatalogV2(
            countryAtoms = mapOf("ru" to listOf("ru", "vk.com"), "de" to listOf("de", "n26.com")),
        )

        val inGermany = CountryBypassPresets.effectiveDomainBypass(emptyList(), "de", v2 = v2)

        assertTrue(inGermany == listOf("de", "n26.com"))
        assertTrue("ru" !in inGermany, "a german network must not bypass russian atoms")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(emptyList(), "fr", v2 = v2).isEmpty(),
            "an uncatalogued country bypasses nothing even under v2")
        assertTrue(CountryBypassPresets.effectiveDomainBypass(emptyList(), "de", domainsEnabled = false, v2 = v2).isEmpty(),
            "the user toggle gates the automatic catalog under v2 exactly as before")
    }

    @Test
    fun v2CustomAtomsApplyVerbatimAndTheClearedListStaysCleared() {
        val edited = ing.plexus.vpn.core.domain.BypassCatalogV2(
            countryAtoms = mapOf("de" to listOf("de")),
            customAtoms = listOf("example.com"),
        )
        val cleared = ing.plexus.vpn.core.domain.BypassCatalogV2(
            countryAtoms = mapOf("de" to listOf("de")),
            customAtoms = emptyList(),
        )

        assertTrue(CountryBypassPresets.effectiveDomainBypass(emptyList(), "de", v2 = edited) == listOf("example.com"))
        assertTrue(CountryBypassPresets.effectiveDomainBypass(emptyList(), "de", v2 = cleared).isEmpty())
    }

}