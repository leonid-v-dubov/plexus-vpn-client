package ing.plexus.vpn.platform

data class PlatformCapabilities(
    val fullTunnel: Boolean,
    val hardKillSwitch: Boolean,
    val perAppSplitTunneling: Boolean,
    val trustedNetworkAutomation: Boolean,
    val inProcessTunnelService: Boolean,
)

interface PlatformDriver {
    fun capabilities(): PlatformCapabilities
}

object AndroidCapabilityMatrix {
    val capabilities = PlatformCapabilities(
        fullTunnel = true,
        hardKillSwitch = false,
        perAppSplitTunneling = true,
        trustedNetworkAutomation = true,
        inProcessTunnelService = true,
    )
}
