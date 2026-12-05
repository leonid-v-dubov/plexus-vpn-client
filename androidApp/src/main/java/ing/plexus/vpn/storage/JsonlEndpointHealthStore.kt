package ing.plexus.vpn.storage

import android.content.Context
import ing.plexus.vpn.core.control.EndpointHealthCodec
import ing.plexus.vpn.core.control.EndpointHealthRecord
import ing.plexus.vpn.core.control.EndpointHealthStore
import java.io.File

/** Append-first local health journal. Lines contain only endpoint hash ids,
 * coarse/hashed network keys, timestamps, latency and failure classes — never
 * endpoint addresses, UUIDs, subscription URLs or other credential material. */
class JsonlEndpointHealthStore(context: Context) : EndpointHealthStore {
    private val file = File(context.filesDir, FileName)

    override fun load(): List<EndpointHealthRecord> = synchronized(Lock) {
        if (!file.exists()) return@synchronized emptyList()
        val latest = linkedMapOf<String, EndpointHealthRecord>()
        runCatching {
            file.forEachLine { line ->
                EndpointHealthCodec.decode(line)?.let { record -> latest[record.key] = record }
            }
        }
        latest.values.toList()
    }

    override fun append(record: EndpointHealthRecord) {
        synchronized(Lock) {
            file.appendText(EndpointHealthCodec.encode(record) + "\n", Charsets.UTF_8)
            if (file.length() > CompactBytes) compactLocked()
        }
    }

    private fun compactLocked() {
        val latest = load().associateBy { it.key }
        val temp = File(file.parentFile, "$FileName.tmp")
        temp.writeText(latest.values.joinToString("") { EndpointHealthCodec.encode(it) + "\n" }, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(latest.values.joinToString("") { EndpointHealthCodec.encode(it) + "\n" }, Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        private const val FileName = "endpoint-health.jsonl"
        private const val CompactBytes = 96 * 1024L
        private val Lock = Any()
    }
}
