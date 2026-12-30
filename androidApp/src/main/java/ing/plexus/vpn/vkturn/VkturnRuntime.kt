package ing.plexus.vpn.vkturn

import android.content.Context
import android.net.Network
import ing.plexus.vpn.api.AndroidSubscriptionTransport
import ing.plexus.vpn.core.api.SubscriptionTransportFailureKind
import ing.plexus.vpn.core.api.SubscriptionTransportResult
import ing.plexus.vpn.core.api.VkturnMintTransport
import ing.plexus.vpn.core.api.VkturnPeerApi
import ing.plexus.vpn.net.PhysicalNetwork
import ing.plexus.vpn.core.config.VkturnShimConfig
import ing.plexus.vpn.core.config.VkturnShimConfig.VkturnCarrier
import ing.plexus.vpn.core.control.ConnectFailureClass
import ing.plexus.vpn.core.subscription.VkturnDevicePeerError
import ing.plexus.vpn.core.subscription.VkturnDevicePeerManager
import ing.plexus.vpn.core.subscription.VkturnDeviceStore
import ing.plexus.vpn.core.subscription.VkturnKeygen
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.storage.EncryptedSubscriptionStore
import ing.plexus.vpn.vkturnharvest.HarvestOutcome
import ing.plexus.vpn.vkturnharvest.HarvestUrlOpener
import ing.plexus.vpn.vkturnharvest.VkTurnCredentialCache
import ing.plexus.vpn.vkturnharvest.VkTurnHarvesterProviders
import ing.plexus.vpn.vkturnharvest.toShimCredentialJson
import kotlinx.coroutines.runBlocking
import java.io.IOException

/** A connect-level failure of the vkturn candidate. Carries only the failure
 * class — never credential, endpoint or message material. */
class VkturnConnectException(
    val failureClass: ConnectFailureClass,
    cause: Throwable? = null,
) : Exception(cause)

/** One running vkturn fallback: the turnvkmobile shim on 127.0.0.1 and the
 * amneziawg netstack-socks daemon it feeds. The daemon never touches the TUN
 * fd — xray owns the interface in every mode and reaches the tunnel through
 * the loopback socks port. Stopping tears down the whole path; liveness
 * evidence still comes from the normal tunnel traffic verification rather
 * than from pool internals. */
class VkturnSession internal constructor(
    private val shim: GocoreRuntime.ShimHandle,
    private val socks: GocoreRuntime.AwgSocksHandle,
) {
    @Volatile private var stopped = false

    /** Loopback port of the in-process socks5 proxy the compiled xray config
     *  routes default traffic into. */
    val socksPort: Int get() = socks.port()

    fun stop() {
        if (stopped) return
        stopped = true
        socks.stop()
        shim.stop()
    }
}

/** Android edge of the vkturn fallback transport: physical-network binding for
 * control-plane traffic, device-peer provisioning and the connect sequence
 * prescribed by `docs/vkturn-service-integration.md`. Everything gocore does
 * reaches the engine through [GocoreRuntime] reflection, so official-runtime
 * builds degrade to "candidate never exists". */
object VkturnRuntime {
    val gocorePresent: Boolean get() = GocoreRuntime.present

    /** The physical network all vkturn control-plane traffic (peer mint,
     *  credential harvest) must ride — a tunnel-bound mint or harvest would
     *  loop back into our own interface. */
    fun underlyingNetwork(context: Context): Network? = PhysicalNetwork.resolve(context)

    fun mintTransport(context: Context): VkturnMintTransport =
        mintTransport(underlyingNetwork(context))

    fun mintTransport(network: Network?): VkturnMintTransport {
        network ?: return VkturnMintTransport { _, _ ->
            SubscriptionTransportResult.Failure(SubscriptionTransportFailureKind.Network)
        }
        val transport = AndroidSubscriptionTransport { url -> network.openConnection(url) }
        // The mint endpoint lives on the same mirror host the ISP client-hello
        // filter kills, so the fallback mirrors DualPathSubscriptionTransport:
        // a fragmented-flight retry bound to the same physical network. It only
        // runs after the conventional POST fails with a network/TLS error —
        // a definitive HTTP answer is the server's truth on the first attempt.
        val evading = ing.plexus.vpn.api.DpiEvadingSubscriptionTransport { socket ->
            network.bindSocket(socket)
        }
        return VkturnMintTransport { url, jsonBody ->
            when (val first = transport.POST(url, jsonBody)) {
                is SubscriptionTransportResult.Success -> first
                is SubscriptionTransportResult.Failure ->
                    if (first.kind == SubscriptionTransportFailureKind.Network ||
                        first.kind == SubscriptionTransportFailureKind.Tls
                    ) {
                        evading.POST(url, jsonBody)
                    } else {
                        first
                    }
            }
        }
    }

    fun devicePeerManager(
        context: Context,
        store: VkturnDeviceStore = EncryptedSubscriptionStore(context),
        mintTransport: VkturnMintTransport = mintTransport(context),
    ): VkturnDevicePeerManager = VkturnDevicePeerManager(
        store = store,
        keygen = VkturnKeygen {
            GocoreRuntime.generateKeyPair() ?: throw IOException("awg keygen unavailable")
        },
        api = VkturnPeerApi(mintTransport),
        nowEpochSeconds = { System.currentTimeMillis() / 1000L },
    )

    /** The vkturn connect sequence: device peer + fresh credential -> local
     *  shim -> bounded pool establishment -> amneziawg netstack-socks daemon
     *  pointing at the shim's loopback port. The returned session exposes the
     *  socks port the caller compiles into the xray config variant; the daemon
     *  itself never touches the TUN fd. Throws [VkturnConnectException] on
     *  every failure. */
    fun startSession(
        context: Context,
        protect: (Int) -> Boolean,
        diagnosticLog: DiagnosticLog,
        debugLogging: Boolean,
        carrier: VkturnCarrier = VkturnCarrier.Turn,
    ): VkturnSession {
        if (!GocoreRuntime.present) throw VkturnConnectException(ConnectFailureClass.ConfigInvalid)
        val store = EncryptedSubscriptionStore(context)
        val snapshot = runCatching { store.load() }.getOrNull()
        val metadata = snapshot?.vkturn ?: throw VkturnConnectException(ConnectFailureClass.ConfigInvalid)
        val network = underlyingNetwork(context)
            ?: throw VkturnConnectException(ConnectFailureClass.NetworkUnreachable)
        val peerManager = devicePeerManager(context, store, mintTransport(network))
        val peer = peerManager.ensureDevicePeer(snapshot.subscriptionUrl)
        val state = peer.state ?: throw VkturnConnectException(peer.error.failureClass())
        if (peer.error != null) diagnosticLog.verbose("vkturn.peer.error", "kind" to peer.error)

        val cache = VkTurnCredentialCache(
            VkTurnHarvesterProviders.harvesterOrAbsent(HarvestUrlOpener { url -> network.openConnection(url) }),
            store = store,
        )
        // The relayed carrier needs a fresh TURN allocation credential before
        // any machinery starts; the direct carrier touches neither the relay
        // nor the harvester, so it connects cheaper and stays invisible to
        // relay telemetry by construction.
        val target = when (carrier) {
            VkturnCarrier.DirectUdp -> null
            VkturnCarrier.Turn -> {
                val credential = when (val outcome = runBlocking { cache.credential(context, HarvestTimeoutMs) }) {
                    is HarvestOutcome.Success -> outcome.credential
                    is HarvestOutcome.Failure -> throw VkturnConnectException(outcome.failureClass())
                }
                VkturnShimConfig.selectTurnTarget(credential.urls)
                    ?: throw VkturnConnectException(ConnectFailureClass.ConfigInvalid)
            }
        }
        // Store and parser validation already guarantee a non-empty terminator
        // list; the connect path still degrades to a classified failure instead
        // of an unchecked NoSuchElementException if a future payload shape ever
        // violates that contract.
        val terminator = metadata.terminators.firstOrNull()
            ?: throw VkturnConnectException(ConnectFailureClass.ConfigInvalid)
        val shimConfig = VkturnShimConfig.buildShimConfigJson(
            metadata = metadata,
            terminator = terminator,
            target = target,
            debugLog = debugLogging,
            carrier = carrier,
        )
        val shim = try {
            GocoreRuntime.startShim(
                shimConfig,
                protect,
                credentials = { shimCredential(context, cache) },
            ) { kind, _, _, established, total ->
                if (kind == "died" || kind == "rotation_failed") cache.reportAllocationFailure()
                diagnosticLog.verbose(
                    "vkturn.shim.event",
                    "kind" to kind,
                    "established" to established,
                    "total" to total,
                )
            }
        } catch (failure: Exception) {
            throw VkturnConnectException(ConnectFailureClass.EngineCrash, failure)
        }
        try {
            if (!shim.waitEstablished(ShimEstablishTimeoutMs)) {
                throw VkturnConnectException(ConnectFailureClass.ConnectTimeout)
            }
            val socks = try {
                GocoreRuntime.startSocks(
                    peerManager.buildTunnelConfigJson(state, shim.localPort()),
                    protect,
                )
            } catch (failure: Exception) {
                throw VkturnConnectException(ConnectFailureClass.EngineCrash, failure)
            }
            return VkturnSession(shim, socks)
        } catch (failure: Throwable) {
            runCatching { shim.stop() }
            throw failure
        }
    }

    private fun shimCredential(context: Context, cache: VkTurnCredentialCache): String =
        when (val outcome = runBlocking { cache.credential(context, CredentialTimeoutMs) }) {
            is HarvestOutcome.Success -> outcome.credential.toShimCredentialJson()
            is HarvestOutcome.Failure -> throw IOException(
                "turn credential unavailable: " + outcome.javaClass.simpleName,
            )
        }

    private fun VkturnDevicePeerError?.failureClass(): ConnectFailureClass = when (this) {
        null,
        VkturnDevicePeerError.NetworkUnavailable,
        VkturnDevicePeerError.SecureConnectionFailed,
        VkturnDevicePeerError.GatewayUnavailable,
        VkturnDevicePeerError.HttpRejected,
        -> ConnectFailureClass.NetworkUnreachable
        else -> ConnectFailureClass.ConfigInvalid
    }

    private fun HarvestOutcome.Failure.failureClass(): ConnectFailureClass = when (this) {
        is HarvestOutcome.Failure.Network -> ConnectFailureClass.NetworkUnreachable
        else -> ConnectFailureClass.ConnectTimeout
    }

    private const val HarvestTimeoutMs = 20_000L
    private const val CredentialTimeoutMs = 20_000L
    private const val ShimEstablishTimeoutMs = 15_000L
}
