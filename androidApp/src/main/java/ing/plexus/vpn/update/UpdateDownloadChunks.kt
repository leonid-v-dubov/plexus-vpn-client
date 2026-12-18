package ing.plexus.vpn.update

/** Byte-range layout for update artifact chunks. The APK files are immutable,
 * so chunk boundaries can be derived deterministically from the signed size. */
internal object UpdateDownloadChunks {
    const val ParallelConnections = 4

    fun ranges(sizeBytes: Long): List<LongRange> {
        require(sizeBytes > 0L) { "sizeBytes must be positive" }
        val count = ParallelConnections.toLong().coerceAtMost(sizeBytes).toInt()
        val base = sizeBytes / count
        val extra = sizeBytes % count
        var start = 0L
        return (0 until count).map { index ->
            val length = base + if (index.toLong() < extra) 1L else 0L
            val endInclusive = start + length - 1L
            val range = start..endInclusive
            start += length
            range
        }
    }

    fun chunkFileName(fileName: String, index: Int): String = "$fileName.part$index"

    fun assemblyFileName(fileName: String): String = "$fileName.assemble"
}
