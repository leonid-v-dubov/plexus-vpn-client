package ing.plexus.vpn.core.subscription

import ing.plexus.vpn.core.api.VkturnMintError
import ing.plexus.vpn.core.api.VkturnMintResult
import ing.plexus.vpn.core.api.VkturnPeerApi
import ing.plexus.vpn.core.domain.VkturnDeviceState
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Encrypted persistence seam for the per-installation vkturn device peer. The
 * stored state carries the device private key, so implementations must encrypt
 * at rest exactly like the subscription snapshot store. */
interface VkturnDeviceStore {
    fun loadVkturnDevice(): VkturnDeviceState?
    fun saveVkturnDevice(state: VkturnDeviceState)
    fun clearVkturnDevice()
}

/** Device x25519 keypair generator, bridged at the platform edge to the
 * gomobile awgmobile runtime. Returns (privateKey, publicKey) as base64
 * encodings; the private half must never leave the device. */
fun interface VkturnKeygen {
    fun generate(): Pair<String, String>
}

enum class VkturnDevicePeerError {
    InvalidUrl,
    SecureConnectionFailed,
    NetworkUnavailable,
    TokenUnknown,
    RequestMalformed,
    GatewayUnavailable,
    HttpRejected,
    MalformedResponse,
    KeygenUnavailable,
    StorageUnavailable,
}

/** Mirrors [SubscriptionOperationResult]: on a mint or storage failure the
 * previously stored peer (if any) rides along so the caller can keep using or
 * discarding it deliberately. */
data class VkturnDevicePeerResult(
    val state: VkturnDeviceState?,
    val error: VkturnDevicePeerError? = null,
) {
    val success: Boolean get() = error == null && state != null
}

/** Owns the lifecycle of the per-installation vkturn device peer: reuse of a
 * healthy stored peer, key generation, minting against the subscription token
 * and emitting the awgmobile tunnel configuration. Re-minting on the server is
 * idempotent (same deviceId + publicKey returns the existing peer, a new
 * publicKey replaces it), so the client only mints when it lacks a usable
 * stored peer for the current subscription. */
@OptIn(ExperimentalUuidApi::class)
class VkturnDevicePeerManager(
    private val store: VkturnDeviceStore,
    private val keygen: VkturnKeygen,
    private val api: VkturnPeerApi,
    private val nowEpochSeconds: () -> Long,
    private val newDeviceId: () -> String = { Uuid.random().toString() },
) {
    fun ensureDevicePeer(subscriptionUrl: String): VkturnDevicePeerResult {
        val stored = runCatching { store.loadVkturnDevice() }.getOrNull()
        if (stored != null && isWellFormed(stored) && stored.subscriptionUrl == subscriptionUrl) {
            return VkturnDevicePeerResult(stored)
        }
        // A stored peer whose key material no longer validates is dropped
        // outright; a healthy peer minted against another subscription is kept
        // as the fallback result and supplies the stable per-install deviceId.
        if (stored != null && !isWellFormed(stored)) {
            runCatching { store.clearVkturnDevice() }
        }
        val healthy = stored?.takeIf { isWellFormed(it) }
        val deviceId = healthy?.deviceId ?: newDeviceId()
        return mintAndStore(subscriptionUrl, deviceId, previous = healthy)
    }

    /** Re-key: mints a fresh keypair for the same install deviceId; the server
     * replaces the previous device peer. */
    fun rotate(subscriptionUrl: String): VkturnDevicePeerResult {
        val stored = runCatching { store.loadVkturnDevice() }.getOrNull()
            ?.takeIf { isWellFormed(it) }
        val deviceId = stored?.deviceId ?: newDeviceId()
        return mintAndStore(subscriptionUrl, deviceId, previous = stored)
    }

    fun clear(): Boolean = runCatching { store.clearVkturnDevice() }.isSuccess

    private fun mintAndStore(
        subscriptionUrl: String,
        deviceId: String,
        previous: VkturnDeviceState?,
    ): VkturnDevicePeerResult {
        val keypair = runCatching { keygen.generate() }.getOrNull()
        if (keypair == null || !isX25519Key(keypair.first) || !isX25519Key(keypair.second)) {
            return VkturnDevicePeerResult(previous, VkturnDevicePeerError.KeygenUnavailable)
        }
        val params = when (val mint = api.mint(subscriptionUrl, deviceId, keypair.second)) {
            is VkturnMintResult.Failure -> return VkturnDevicePeerResult(
                previous,
                mint.error.toDevicePeerError(),
            )
            is VkturnMintResult.Success -> mint.params
        }
        val state = VkturnDeviceState(
            deviceId = deviceId,
            privateKey = keypair.first,
            publicKey = keypair.second,
            address = params.address,
            serverPublicKey = params.serverPublicKey,
            jc = params.jc,
            jmin = params.jmin,
            jmax = params.jmax,
            s1 = params.s1,
            s2 = params.s2,
            h1 = params.h1,
            h2 = params.h2,
            h3 = params.h3,
            h4 = params.h4,
            mtu = params.mtu,
            persistentKeepalive = params.persistentKeepalive,
            subscriptionUrl = subscriptionUrl,
            mintedAtEpochSeconds = nowEpochSeconds(),
        )
        return runCatching {
            store.saveVkturnDevice(state)
            VkturnDevicePeerResult(state)
        }.getOrElse {
            VkturnDevicePeerResult(previous, VkturnDevicePeerError.StorageUnavailable)
        }
    }

    /** Emits the awgmobile engine `Config` JSON for a connected local vkturn
     * shim. Absent obfuscation ints default to zero exactly like an AWG config
     * without obfuscation; the endpoint is always the local shim, never a
     * server address. */
    fun buildTunnelConfigJson(state: VkturnDeviceState, shimPort: Int): String = buildString {
        append('{')
        jsonStringField("private_key", state.privateKey); append(',')
        jsonStringField("address", state.address); append(',')
        jsonStringField("server_pub", state.serverPublicKey); append(',')
        jsonStringField("endpoint", "127.0.0.1:$shimPort"); append(',')
        append("\"jc\":").append(state.jc ?: 0); append(',')
        append("\"jmin\":").append(state.jmin ?: 0); append(',')
        append("\"jmax\":").append(state.jmax ?: 0); append(',')
        append("\"s1\":").append(state.s1 ?: 0); append(',')
        append("\"s2\":").append(state.s2 ?: 0); append(',')
        append("\"h1\":").append(state.h1 ?: 0); append(',')
        append("\"h2\":").append(state.h2 ?: 0); append(',')
        append("\"h3\":").append(state.h3 ?: 0); append(',')
        append("\"h4\":").append(state.h4 ?: 0); append(',')
        append("\"persistent_keepalive\":").append(state.persistentKeepalive); append(',')
        append("\"mtu\":").append(state.mtu)
        append('}')
    }

    private fun StringBuilder.jsonStringField(name: String, value: String) {
        append('"').append(name).append("\":\"")
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') {
                    append("\\u")
                    for (shift in intArrayOf(12, 8, 4, 0)) {
                        append("0123456789abcdef"[(ch.code ushr shift) and 0xf])
                    }
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    /** Structural consistency check on stored key material — every key must be
     * a base64 x25519 encoding and the address must keep the minted shape.
     * True private/public derivation is x25519 work only the gomobile runtime
     * can do, so a pair that survives this check is well-formed but not
     * cryptographically proven to match. */
    @OptIn(ExperimentalEncodingApi::class)
    private fun isWellFormed(state: VkturnDeviceState): Boolean =
        state.deviceId.isNotBlank() &&
            addressPattern.matches(state.address) &&
            isX25519Key(state.privateKey) &&
            isX25519Key(state.publicKey) &&
            isX25519Key(state.serverPublicKey)

    @OptIn(ExperimentalEncodingApi::class)
    private fun isX25519Key(value: String): Boolean =
        x25519KeyPattern.matches(value) &&
            runCatching { Base64.decode(value).size == X25519KeyBytes }.getOrDefault(false)

    private fun VkturnMintError.toDevicePeerError(): VkturnDevicePeerError = when (this) {
        VkturnMintError.InvalidUrl -> VkturnDevicePeerError.InvalidUrl
        VkturnMintError.SecureConnectionFailed -> VkturnDevicePeerError.SecureConnectionFailed
        VkturnMintError.NetworkUnavailable -> VkturnDevicePeerError.NetworkUnavailable
        VkturnMintError.TokenUnknown -> VkturnDevicePeerError.TokenUnknown
        VkturnMintError.RequestMalformed -> VkturnDevicePeerError.RequestMalformed
        VkturnMintError.GatewayUnavailable -> VkturnDevicePeerError.GatewayUnavailable
        VkturnMintError.HttpRejected -> VkturnDevicePeerError.HttpRejected
        VkturnMintError.MalformedResponse -> VkturnDevicePeerError.MalformedResponse
    }

    companion object {
        private const val X25519KeyBytes = 32
        private val addressPattern = Regex("""\d+\.\d+\.\d+\.\d+/\d+""")
        private val x25519KeyPattern = Regex("[A-Za-z0-9+/]{43}=")
    }
}
