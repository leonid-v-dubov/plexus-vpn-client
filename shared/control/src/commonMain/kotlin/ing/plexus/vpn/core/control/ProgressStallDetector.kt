package ing.plexus.vpn.core.control

class ProgressStallDetector {
    private var lastBytes: Long? = null
    private var lastChangeAtMs: Long? = null

    fun isStalled(downloadedBytes: Long, nowMs: Long, stallAfterMs: Long): Boolean {
        val previousBytes = lastBytes
        val previousChangeAt = lastChangeAtMs
        if (previousBytes == null || previousChangeAt == null || previousBytes != downloadedBytes || nowMs < previousChangeAt) {
            lastBytes = downloadedBytes
            lastChangeAtMs = nowMs
            return false
        }
        return nowMs - previousChangeAt >= stallAfterMs
    }
}
