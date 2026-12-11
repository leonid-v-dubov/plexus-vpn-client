package ing.plexus.vpn.vkturnharvest

import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewVkTurnHarvesterInstrumentedTest {
    @Test
    fun harvestsTwoIndependentCredentials() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val harvester = WebViewVkTurnHarvester()

        val first = harvester.harvest(context, timeoutMs = 30_000)
        val second = harvester.harvest(context, timeoutMs = 30_000)
        val resultFile = File(context.getExternalFilesDir(null) ?: context.filesDir, RESULT_FILE)
        resultFile.writeText(
            buildJsonObject {
                putJsonObject("first") { putOutcome(first) }
                putJsonObject("second") { putOutcome(second) }
                put("cookieCountAfterHarvest", cookieCount())
            }.toString(),
        )

        assertTrue("first harvest failed; inspect $RESULT_FILE", first is HarvestOutcome.Success)
        assertTrue("second harvest failed; inspect $RESULT_FILE", second is HarvestOutcome.Success)
        assertEqualsNoCookies()
        val firstCredential = (first as HarvestOutcome.Success).credential
        val secondCredential = (second as HarvestOutcome.Success).credential
        assertNotEquals(firstCredential.username, secondCredential.username)
        assertNotEquals(firstCredential.credential, secondCredential.credential)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putOutcome(outcome: HarvestOutcome) {
        when (outcome) {
            is HarvestOutcome.Success -> {
                put("type", "success")
                put("elapsedMs", outcome.elapsedMs)
                putJsonObject("credential") {
                    putJsonArray("urls") { outcome.credential.urls.forEach { url -> add(JsonPrimitive(url)) } }
                    put("username", outcome.credential.username)
                    put("credential", outcome.credential.credential)
                    put("expiresAtEpochSec", outcome.credential.expiresAtEpochSec)
                    put("harvestedAtEpochSec", outcome.credential.harvestedAtEpochSec)
                }
            }
            is HarvestOutcome.Failure.AntiBot -> {
                put("type", "antibot")
                put("detail", outcome.detail)
            }
            is HarvestOutcome.Failure.ChainBroken -> {
                put("type", "chain-broken")
                put("stage", outcome.stage)
                put("detail", outcome.detail)
            }
            is HarvestOutcome.Failure.Network -> {
                put("type", "network")
                put("cause", outcome.cause)
            }
            is HarvestOutcome.Failure.Timeout -> {
                put("type", "timeout")
                put("stage", outcome.stage)
            }
        }
    }

    private fun assertEqualsNoCookies() {
        val cookieManager = CookieManager.getInstance()
        val hosts = listOf(
            "https://myteam.mail.ru",
            "https://u.myteam.vmailru.net",
            "https://calls.okcdn.ru",
        )
        hosts.forEach { host ->
            assertTrue("cookie state survived for a harvest host", cookieManager.getCookie(host).isNullOrBlank())
        }
    }

    private fun cookieCount(): Int {
        val cookieManager = CookieManager.getInstance()
        return listOf(
            "https://myteam.mail.ru",
            "https://u.myteam.vmailru.net",
            "https://calls.okcdn.ru",
        ).count { host -> !cookieManager.getCookie(host).isNullOrBlank() }
    }

    private companion object {
        const val RESULT_FILE = "vkturn-harvest-result.json"
    }
}
