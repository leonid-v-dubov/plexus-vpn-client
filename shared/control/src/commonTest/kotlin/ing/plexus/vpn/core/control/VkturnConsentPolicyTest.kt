package ing.plexus.vpn.core.control

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VkturnConsentPolicyTest {

    @Test
    fun consentIsValidOnlyBeforeItsExpiry() {
        val now = 1_000_000L
        assertFalse(VkturnConsentPolicy.consentValid(0L, now), "no consent stored")
        assertFalse(VkturnConsentPolicy.consentValid(now, now), "exact expiry instant is already invalid")
        assertFalse(VkturnConsentPolicy.consentValid(now - 1, now), "expired consent")
        assertTrue(VkturnConsentPolicy.consentValid(now + 1, now), "future expiry still valid")
    }

    @Test
    fun grantExpiresAfterTheValidityWindow() {
        val grantedAt = 5_000_000L
        assertEquals(
            grantedAt + VkturnConsentPolicy.ConsentValidityMs,
            VkturnConsentPolicy.consentExpiryFor(grantedAt),
        )
    }

    @Test
    fun declineCooldownLapsesAfterItsWindow() {
        val declinedAt = 1_000_000L
        assertTrue(
            VkturnConsentPolicy.declineCooldownActive(declinedAt, declinedAt + 1),
            "immediately after declining the cooldown is active",
        )
        assertTrue(
            VkturnConsentPolicy.declineCooldownActive(
                declinedAt,
                declinedAt + VkturnConsentPolicy.DeclineCooldownMs - 1,
            ),
        )
        assertFalse(
            VkturnConsentPolicy.declineCooldownActive(
                declinedAt,
                declinedAt + VkturnConsentPolicy.DeclineCooldownMs,
            ),
            "the cooldown lapses exactly at its window",
        )
        assertFalse(
            VkturnConsentPolicy.declineCooldownActive(0L, declinedAt),
            "never declined means no cooldown",
        )
    }

    @Test
    fun promptRequiresTheFullBoundary() {
        assertTrue(
            VkturnConsentPolicy.shouldPromptForConsent(
                gocorePresent = true,
                metadataPresent = true,
                consentValidNow = false,
                declineCooldownActiveNow = false,
            ),
            "everything failed and the reserve exists unconsented — ask",
        )
    }

    @Test
    fun promptIsFailClosedOnEveryGate() {
        val base = listOf(true, true, false, false)
        // missing runtime
        assertFalse(prompt(base[0].let { false }, base[1], base[2], base[3]))
        // no metadata in the subscription (no server-side grant)
        assertFalse(prompt(base[0], false, base[2], base[3]))
        // consent already valid — the transport engages without any prompt
        assertFalse(prompt(base[0], base[1], true, base[3]))
        // decline cooldown active
        assertFalse(prompt(base[0], base[1], base[2], true))
    }

    private fun prompt(gocore: Boolean, metadata: Boolean, consent: Boolean, cooldown: Boolean) =
        VkturnConsentPolicy.shouldPromptForConsent(gocore, metadata, consent, cooldown)
}
