package ing.plexus.vpn.core.control

data class SessionStatsTotals(
    val uptimeSeconds: Long,
    val downloadBytes: Long?,
    val uploadBytes: Long?,
)

object SessionStatsCalculator {
    fun totals(
        startedAtSeconds: Long,
        downloadBytesAtStart: Long?,
        uploadBytesAtStart: Long?,
        nowSeconds: Long,
        currentDownloadBytes: Long?,
        currentUploadBytes: Long?,
    ): SessionStatsTotals = SessionStatsTotals(
        uptimeSeconds = (nowSeconds - startedAtSeconds).coerceAtLeast(0L),
        downloadBytes = counterDelta(downloadBytesAtStart, currentDownloadBytes),
        uploadBytes = counterDelta(uploadBytesAtStart, currentUploadBytes),
    )

    private fun counterDelta(start: Long?, current: Long?): Long? {
        if (start == null || current == null || start < 0L || current < 0L) return null
        return (current - start).coerceAtLeast(0L)
    }
}
