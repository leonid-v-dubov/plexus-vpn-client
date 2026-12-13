package ing.plexus.vpn.core.control

/** Time-bounded consent policy for the vkturn censorship-fallback transport.
 * The fallback rides third-party relay infrastructure with inherent abuse and
 * flow-visibility exposure, so engaging it requires the user's explicit
 * informed consent — granted contextually when every regular transport has
 * failed, never silently. Consent is deliberately time-limited: it expires
 * after [ConsentValidityMs] and the next total-failure incident asks again.
 * Declining suppresses the prompt for [DeclineCooldownMs] so a user who
 * refuses the transport is not nagged by every retry cycle of a sustained
 * outage. All functions are pure; wall-clock reading and persistence live in
 * the platform layer. */
object VkturnConsentPolicy {
    /** How long a granted consent stays valid: 7 days. The owner decision is
     *  a limited memory rather than a permanent opt-in — risk awareness decays,
     *  so the consent expires and is re-asked at the next real incident. */
    const val ConsentValidityMs = 7L * 24 * 60 * 60 * 1000

    /** How long a decline suppresses re-prompting: 24 hours. */
    const val DeclineCooldownMs = 24L * 60 * 60 * 1000

    fun consentValid(consentExpiresAtMs: Long, nowMs: Long): Boolean =
        consentExpiresAtMs > nowMs

    fun declineCooldownActive(declinedAtMs: Long, nowMs: Long): Boolean =
        declinedAtMs > 0L && nowMs - declinedAtMs < DeclineCooldownMs

    /** Whether a total connect failure must surface the reserve-channel
     *  consent decision to the user. Every gate is fail-closed:
     *  - the combined gocore runtime must be bundled into the build,
     *  - the subscription must carry vkturn terminator metadata (the server
     *    renders it only for accounts holding the explicit role grant),
     *  - no valid consent may exist (a valid consent simply engages the
     *    transport without any prompt),
     *  - the decline cool-down must have lapsed. */
    fun shouldPromptForConsent(
        gocorePresent: Boolean,
        metadataPresent: Boolean,
        consentValidNow: Boolean,
        declineCooldownActiveNow: Boolean,
    ): Boolean =
        gocorePresent && metadataPresent && !consentValidNow && !declineCooldownActiveNow

    fun consentExpiryFor(grantedAtMs: Long): Long = grantedAtMs + ConsentValidityMs
}
