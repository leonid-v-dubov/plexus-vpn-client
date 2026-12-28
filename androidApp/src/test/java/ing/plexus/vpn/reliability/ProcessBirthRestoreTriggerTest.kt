package ing.plexus.vpn.reliability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessBirthRestoreTriggerTest {
    @Test
    fun `process birth evaluation is deferred to the posted main-thread turn`() {
        var postedAction: (() -> Unit)? = null
        val evaluatedSources = mutableListOf<String>()
        val trigger = ProcessBirthRestoreTrigger(
            post = { action -> postedAction = action },
            evaluate = { source -> evaluatedSources += source },
        )

        trigger.enqueue()

        assertNotNull(postedAction)
        assertTrue("evaluation must not run inline in Application.onCreate", evaluatedSources.isEmpty())
        postedAction?.invoke()
        assertEquals(listOf(ProcessBirthRestoreTrigger.Source), evaluatedSources)
    }

    @Test
    fun `trigger source names the process-start evidence path`() {
        assertEquals("process-start", ProcessBirthRestoreTrigger.Source)
    }
}
