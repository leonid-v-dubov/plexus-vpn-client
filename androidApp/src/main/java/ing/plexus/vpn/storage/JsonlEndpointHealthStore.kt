package ing.plexus.vpn.storage

import android.content.Context
import android.util.Log
import ing.plexus.vpn.core.control.EndpointHealthCodec
import ing.plexus.vpn.core.control.EndpointHealthEvent
import ing.plexus.vpn.core.control.EndpointHealthEventLine
import ing.plexus.vpn.core.control.EndpointHealthJournal
import ing.plexus.vpn.core.control.EndpointHealthRecord
import ing.plexus.vpn.core.control.EndpointHealthRepository
import ing.plexus.vpn.core.control.EndpointHealthStore
import ing.plexus.vpn.core.control.EndpointPingEventLine
import ing.plexus.vpn.core.control.EndpointThroughputEventLine
import ing.plexus.vpn.core.control.ThroughputEvidenceConfig
import java.io.File

/** Append-first local health journal. Lines contain only endpoint hash ids,
 * coarse/hashed network keys, timestamps, latency and failure classes — never
 * endpoint addresses, UUIDs, subscription URLs or other credential material.
 * Mutations append single-event lines so per-write volume stays flat instead
 * of growing with the embedded event window; full record lines appear only as
 * compaction snapshots, and replay folds both shapes in file order. */
class JsonlEndpointHealthStore(
    context: Context,
    private val windowSize: Int = EndpointHealthRepository.DefaultWindowSize,
    private val throughputConfig: ThroughputEvidenceConfig = ThroughputEvidenceConfig(),
) : EndpointHealthStore {
    private val file = File(context.filesDir, FileName)

    override fun load(): List<EndpointHealthRecord> = synchronized(Lock) {
        if (!file.exists()) return@synchronized emptyList()
        EndpointHealthJournal.replay(readLinesLocked().asSequence(), windowSize, throughputConfig)
    }

    override fun appendEvent(endpointId: String, networkKey: String, event: EndpointHealthEvent) {
        synchronized(Lock) {
            try {
                file.appendText(
                    EndpointHealthCodec.encodeEvent(EndpointHealthEventLine(endpointId, networkKey, event)) + "\n",
                    Charsets.UTF_8,
                )
            } catch (error: Throwable) {
                // Failure detail only — never line contents. Rethrown so the
                // repository rolls back instead of splitting memory from disk.
                Log.w(LogTag, "health journal append failed: ${error.javaClass.simpleName}")
                throw error
            }
            if (file.length() > CompactBytes) compactLocked()
        }
    }

    override fun appendThroughputEvent(line: EndpointThroughputEventLine) {
        synchronized(Lock) {
            try {
                file.appendText(EndpointHealthCodec.encodeThroughputEvent(line) + "\n", Charsets.UTF_8)
            } catch (error: Throwable) {
                Log.w(LogTag, "health journal append failed: ${error.javaClass.simpleName}")
                throw error
            }
            if (file.length() > CompactBytes) compactLocked()
        }
    }

    override fun appendPingEvent(line: EndpointPingEventLine) {
        synchronized(Lock) {
            try {
                file.appendText(EndpointHealthCodec.encodePingEvent(line) + "\n", Charsets.UTF_8)
            } catch (error: Throwable) {
                Log.w(LogTag, "health journal append failed: ${error.javaClass.simpleName}")
                throw error
            }
            if (file.length() > CompactBytes) compactLocked()
        }
    }

    private fun compactLocked() {
        val records = EndpointHealthJournal.replay(readLinesLocked().asSequence(), windowSize, throughputConfig)
        val body = records.joinToString("") { EndpointHealthCodec.encode(it) + "\n" }
        val temp = File(file.parentFile, "$FileName.tmp")
        temp.writeText(body, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(body, Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun readLinesLocked(): List<String> =
        runCatching { file.readLines() }.getOrDefault(emptyList())

    companion object {
        private const val FileName = "endpoint-health.jsonl"
        private const val LogTag = "EndpointHealthStore"
        private const val CompactBytes = 96 * 1024L
        private val Lock = Any()
    }
}
