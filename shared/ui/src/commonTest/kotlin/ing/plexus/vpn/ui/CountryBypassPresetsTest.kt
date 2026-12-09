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
}
