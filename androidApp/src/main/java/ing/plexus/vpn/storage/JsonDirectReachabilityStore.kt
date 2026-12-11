package ing.plexus.vpn.storage

import android.content.Context
import android.util.Log
import ing.plexus.vpn.core.control.DirectReachabilityCodec
import ing.plexus.vpn.core.control.DirectReachabilityRecord
import ing.plexus.vpn.core.control.DirectReachabilityStore
import java.io.File

/** Local persistence for vkturn direct-RU-reachability evidence. Lines contain
 * only hashed/coarse network keys, counters and timestamps — never probe
 * targets, endpoint addresses or credential material. The data set is a
 * handful of records, so each mutation rewrites the file atomically through a
 * temp file, keeping the durable-before-return contract of the health journal. */
class JsonDirectReachabilityStore(context: Context) : DirectReachabilityStore {
    private val file = File(context.filesDir, FileName)

    override fun load(): Map<String, DirectReachabilityRecord> = synchronized(Lock) {
        if (!file.exists()) return@synchronized emptyMap()
        runCatching { DirectReachabilityCodec.decode(file.readText(Charsets.UTF_8)) }
            .getOrDefault(emptyMap())
    }

    override fun persist(records: Map<String, DirectReachabilityRecord>) {
        synchronized(Lock) {
            val body = DirectReachabilityCodec.encode(records)
            val temp = File(file.parentFile, "$FileName.tmp")
            try {
                temp.writeText(body, Charsets.UTF_8)
                if (!temp.renameTo(file)) {
                    file.writeText(body, Charsets.UTF_8)
                    temp.delete()
                }
            } catch (error: Throwable) {
                // Failure detail only — never record contents. Rethrown so the
                // repository rolls back instead of splitting memory from disk.
                Log.w(LogTag, "direct-reachability persist failed: ${error.javaClass.simpleName}")
                throw error
            }
        }
    }

    companion object {
        private const val FileName = "direct-reachability.json"
        private const val LogTag = "DirectReachabilityStore"
        private val Lock = Any()
    }
}
