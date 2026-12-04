package ing.plexus.vpn.tunnel.contract

import kotlinx.serialization.Serializable

const val TunnelContractMajor = 1
const val TunnelContractMinor = 0

@Serializable
data class TunnelContractVersion(
    val major: Int = TunnelContractMajor,
    val minor: Int = TunnelContractMinor,
)

@Serializable
sealed interface TunnelCommand {
    @Serializable
    data class Start(val version: TunnelContractVersion, val configRef: String) : TunnelCommand
    @Serializable
    data class Stop(val version: TunnelContractVersion) : TunnelCommand
    @Serializable
    data class Status(val version: TunnelContractVersion) : TunnelCommand
}

@Serializable
data class TunnelStatus(
    val running: Boolean,
    val endpointId: String? = null,
    val bytesUp: Long = 0,
    val bytesDown: Long = 0,
    val error: String? = null,
)
