package ing.plexus.vpn.diagnostics

import android.content.Context
import ing.plexus.vpn.reliability.VpnProcessDeathRecorder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.Locale

class DiagnosticLog(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    private val directory = File(appContext.filesDir, "diagnostics")
    private val currentFile = File(directory, "diagnostics.log")
    private val rotatedFile = File(directory, "diagnostics.log.1")

    val verboseEnabled: Boolean
        get() = preferences.getBoolean(KeyVerboseEnabled, false)

    fun setVerboseEnabled(enabled: Boolean) {
        if (verboseEnabled == enabled) return
        preferences.edit().putBoolean(KeyVerboseEnabled, enabled).apply()
        basic("diagnostics.verbose.changed", "enabled" to enabled)
    }

    fun basic(event: String, vararg fields: Pair<String, Any?>) {
        append(verbose = false, event = event, fields = fields)
    }

    fun verbose(event: String, vararg fields: Pair<String, Any?>) {
        append(verbose = true, event = event, fields = fields)
    }

    fun exportTo(target: File): Boolean = runCatching {
        synchronized(WriteLock) {
            target.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) return false
            }
            target.outputStream().buffered().use { output -> writeExportLocked(output) }
        }
        true
    }.getOrDefault(false)

    /** In-memory export for an explicit user-initiated feedback attachment. The
     * ring buffer is small by design, so this never materializes user traffic or
     * unbounded payloads. */
    fun exportBytes(): ByteArray? = runCatching {
        synchronized(WriteLock) {
            val output = ByteArrayOutputStream(ExportInitialBytes)
            writeExportLocked(output)
            output.toByteArray()
        }
    }.getOrNull()

    private fun writeExportLocked(output: OutputStream) {
        output.write(ExportHeader.toByteArray(Charsets.UTF_8))
        listOf(rotatedFile, currentFile).forEach { file ->
            if (file.isFile) file.inputStream().buffered().use { it.copyTo(output) }
        }
        // The process-death forensic journal is the decisive evidence for
        // sticky-restart investigations (reason/subreason/importance per
        // death). Without embedding it, the export is blind exactly where
        // OEM kill patterns matter. The journal is small (<=50 lines) and
        // already sanitized by its writer.
        val journal = File(appContext.filesDir, VpnProcessDeathRecorder.JournalFileName)
        if (journal.isFile) {
            output.write(JournalHeader.toByteArray(Charsets.UTF_8))
            journal.inputStream().buffered().use { it.copyTo(output) }
        }
    }

    fun storedBytes(): Long = synchronized(WriteLock) {
        (if (rotatedFile.isFile) rotatedFile.length() else 0L) +
            (if (currentFile.isFile) currentFile.length() else 0L)
    }

    private fun append(verbose: Boolean, event: String, fields: Array<out Pair<String, Any?>>) {
        if (verbose && !verboseEnabled) return
        runCatching {
            val line = buildString {
                append(Instant.now().toString())
                append(' ')
                append(if (verbose) "verbose" else "basic")
                append(' ')
                append(safeText(event))
                fields.forEach { (key, value) ->
                    append(' ')
                    append(safeText(key))
                    append('=')
                    append(renderValue(value))
                }
                append('\n')
            }.toByteArray(Charsets.UTF_8)
            synchronized(WriteLock) {
                if (!directory.exists() && !directory.mkdirs()) return
                if (currentFile.exists() && currentFile.length() + line.size > MaxChunkBytes && !rotateLocked()) return
                currentFile.appendBytes(line)
            }
        }
    }

    private fun rotateLocked(): Boolean {
        if (!currentFile.exists()) return true
        if (rotatedFile.exists() && !rotatedFile.delete()) return false
        if (currentFile.renameTo(rotatedFile)) return true
        return runCatching {
            rotatedFile.writeBytes(currentFile.readBytes())
            if (!currentFile.delete()) return false
            true
        }.getOrDefault(false)
    }

    private fun renderValue(value: Any?): String = safeText(
        when (value) {
            null -> "null"
            is Throwable -> value.javaClass.simpleName.ifBlank { "Throwable" }
            is Enum<*> -> value.name.lowercase(Locale.US)
            else -> value.toString()
        },
    )

    private fun safeText(value: String): String = value
        .map { character -> if (character.isLetterOrDigit() || character in "._-") character else '_' }
        .joinToString("")
        .take(MaxFieldChars)
        .ifBlank { "empty" }

    companion object {
        private const val PreferencesName = "diagnostics"
        private const val KeyVerboseEnabled = "verbose_enabled"
        private const val MaxChunkBytes = 192 * 1024
        private const val MaxFieldChars = 96
        private const val ExportInitialBytes = 384 * 1024
        private const val ExportHeader = "# Plexus VPN diagnostic log\n# local-only sanitized operational events\n"
        private const val JournalHeader = "# process death journal (platform exit reasons, jsonl)\n"
        private val WriteLock = Any()
    }
}
