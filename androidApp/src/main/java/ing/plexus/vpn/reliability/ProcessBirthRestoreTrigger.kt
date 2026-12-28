package ing.plexus.vpn.reliability

/** Process birth is itself the earliest restore trigger after an OEM kill.
 * Evaluation is deliberately posted, not run inline: when the birth was caused
 * by a sticky VPN-service start, the service creation transaction must win the
 * main-thread ordering and the evaluation then observes the already active
 * service state instead of starting a duplicate connect. */
internal class ProcessBirthRestoreTrigger(
    private val post: (() -> Unit) -> Unit,
    private val evaluate: (String) -> Unit,
) {
    fun enqueue() {
        post { evaluate(Source) }
    }

    companion object {
        const val Source = "process-start"
    }
}
