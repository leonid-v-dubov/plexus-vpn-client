package ing.plexus.vpn.vpn

import android.net.TrafficStats
import android.os.Build

object TunnelInterfaceTraffic {
    data class Counters(
        val downloadBytes: Long,
        val uploadBytes: Long,
    )

    fun current(interfaceName: String): Counters? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val downloadBytes = TrafficStats.getRxBytes(interfaceName)
        val uploadBytes = TrafficStats.getTxBytes(interfaceName)
        if (downloadBytes == TrafficStats.UNSUPPORTED.toLong() ||
            uploadBytes == TrafficStats.UNSUPPORTED.toLong()
        ) {
            return null
        }
        return Counters(downloadBytes, uploadBytes)
    }
}
