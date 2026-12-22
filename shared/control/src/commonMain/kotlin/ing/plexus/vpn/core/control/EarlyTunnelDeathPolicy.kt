package ing.plexus.vpn.core.control

/** Early-death evidence for verified tunnels that die immediately afterwards.
 * Connect verification is a single shot: behavioral DPI shaping can pass the
 * handshake and the first probe, then freeze the flow within seconds. A death
 * inside [DeathWindowMs] therefore carries ConnectFailureClass.EarlyTunnelDeath
 * — connect-level evidence, not a weak passive tick. When several DISTINCT
 * physical primary paths die that way inside one short incident window the
 * whole primary class is suspect, so selection escalates the reserve transport
 * above every primary instead of cycling through same-class siblings that
 * share the same fate. */
object EarlyTunnelDeathPolicy {
    /** A monitor-declared dead tunnel counts as early death only while the
     *  fresh path is young — measured from connect success or the latest
     *  physical network change, whichever is newer. Beyond the window an
     *  ordinary verification failure stays ordinary evidence. */
    const val DeathWindowMs = 3L * 60L * 1000L

    /** Distinct physical primary paths that must die early before the class
     *  penalty fires. One path is evidence against that path; two say the
     *  class itself is being shaped. */
    const val EscalationDistinctPaths = 2

    /** Early-death marks describe one incident on one network, not a durable
     *  route property: they stop counting for escalation once they age out. */
    const val EscalationEvidenceWindowSeconds = 15L * 60L

    fun isEarlyDeath(pathAgeMs: Long): Boolean = pathAgeMs in 0L..DeathWindowMs
}
