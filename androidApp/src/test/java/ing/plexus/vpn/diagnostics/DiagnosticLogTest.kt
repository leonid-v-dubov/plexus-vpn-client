package ing.plexus.vpn.diagnostics

import ing.plexus.vpn.FakeAndroidContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticLogTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `verbose events are written only after opt in`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val log = DiagnosticLog(context)
        val export = File(temporaryFolder.newFolder(), "export.txt")

        log.verbose("hidden.verbose")
        log.basic("visible.basic")
        assertTrue(log.exportTo(export))
        var text = export.readText()
        assertTrue(text.contains("visible.basic"))
        assertFalse(text.contains("hidden.verbose"))

        log.setVerboseEnabled(true)
        log.verbose("shown.verbose")
        assertTrue(log.exportTo(export))
        text = export.readText()
        assertTrue(text.contains("shown.verbose"))
    }

    @Test
    fun `in memory export carries the same sanitized log`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val log = DiagnosticLog(context)

        log.basic("memory.export")

        val exported = log.exportBytes()
        assertTrue(exported != null)
        val text = exported!!.decodeToString()
        assertTrue(text.contains("# Plexus VPN diagnostic log"))
        assertTrue(text.contains("memory.export"))
    }

    @Test
    fun `ring buffer rotation bounds local storage`() {
        val context = FakeAndroidContext(temporaryFolder.newFolder())
        val log = DiagnosticLog(context)
        val padding = "x".repeat(90)

        repeat(3_000) { index ->
            log.basic("rotation.event", "index" to index, "padding" to padding)
        }

        assertTrue(log.storedBytes() <= 385 * 1024L)
        val export = File(temporaryFolder.newFolder(), "export.txt")
        assertTrue(log.exportTo(export))
        val text = export.readText()
        assertTrue(text.contains("# Plexus VPN diagnostic log"))
        assertTrue(text.contains("index=2999"))
        assertFalse(text.contains("index=0 "))
    }
}
