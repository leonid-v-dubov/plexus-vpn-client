package ing.plexus.vpn.vkturnharvest

import java.net.URL
import java.net.URLConnection

/** Opens a connection for harvest control-plane traffic. The app passes
 *  `Network::openConnection` of the physical network so harvest requests stay
 *  outside the tunnel; the optionally present harvester implementation only
 *  consumes the hook. */
fun interface HarvestUrlOpener {
    fun open(url: URL): URLConnection
}

/** Factory seam the optional harvester implementation registers through.
 *  The implementation ships in a private artifact and is never part of the
 *  public source tree or public builds: the app resolves the provider by
 *  reflection, exactly like the combined gocore runtime, so builds without
 *  the artifact degrade to "harvester does not exist". */
interface VkTurnHarvesterProvider {
    fun create(opener: HarvestUrlOpener): VkTurnHarvester
}

/** Reflection bridge to the harvester implementation class
 *  `ing.plexus.vpn.vkturnharvest.impl.VkTurnHarvesterProviderImpl`. The class
 *  is present only when the private harvester artifact was compiled into the
 *  build via `-Pplexus.vkturnAar`; every failure to resolve it simply means
 *  the feature is absent. */
object VkTurnHarvesterProviders {
    private const val IMPL_CLASS = "ing.plexus.vpn.vkturnharvest.impl.VkTurnHarvesterProviderImpl"

    val provider: VkTurnHarvesterProvider? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            Class.forName(IMPL_CLASS)
                .getDeclaredConstructor()
                .newInstance() as? VkTurnHarvesterProvider
        }.getOrNull()
    }

    val present: Boolean get() = provider != null

    /** The provider's harvester when the implementation artifact is compiled
     *  in, otherwise a harvester that always reports the chain as broken.
     *  The absent variant keeps every downstream consumer unchanged: the
     *  direct-udp carrier never harvests at all, while the relayed carrier
     *  fails connect honestly instead of crashing on a missing class. */
    fun harvesterOrAbsent(opener: HarvestUrlOpener): VkTurnHarvester =
        provider?.create(opener) ?: AbsentVkTurnHarvester

    private object AbsentVkTurnHarvester : VkTurnHarvester {
        override suspend fun harvest(context: android.content.Context, timeoutMs: Long): HarvestOutcome =
            HarvestOutcome.Failure.ChainBroken(
                stage = "harvester-absent",
                detail = "harvester implementation not compiled into this build",
            )
    }
}
