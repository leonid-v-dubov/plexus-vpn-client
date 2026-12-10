package ing.plexus.vpn.vkturnharvest

import android.content.ContextWrapper
import java.io.IOException
import java.net.URLDecoder
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpVkTurnHarvesterTest {
    private data class RecordedRequest(
        val url: String,
        val contentType: String,
        val body: String,
        val timeoutMs: Int,
    )

    private class ScriptedTransport(
        private val steps: List<() -> HarvestHttpReply>,
    ) : HarvestHttpTransport {
        val requests = mutableListOf<RecordedRequest>()

        override fun post(url: String, contentType: String, body: ByteArray, timeoutMs: Int): HarvestHttpReply {
            requests += RecordedRequest(url, contentType, body.toString(Charsets.UTF_8), timeoutMs)
            val step = steps.getOrNull(requests.size - 1)
                ?: return HarvestHttpReply(500, "unexpected-request")
            return step()
        }
    }

    private val context = ContextWrapper(null)

    @Test
    fun `happy path performs exactly the documented five request chain`() = runBlocking {
        val transport = happyTransport()
        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertEquals(5, transport.requests.size)
        assertEquals(
            "https://u.myteam.vmailru.net/api/v150/rapi/auth/guest?application_key=workspace&format=json",
            transport.requests[0].url,
        )
        assertEquals("https://u.myteam.vmailru.net/wim/aim/startSession", transport.requests[1].url)
        assertEquals(
            "https://u.myteam.vmailru.net/api/v150/rapi/okcalls/getAuthToken?application_key=workspace&format=json",
            transport.requests[2].url,
        )
        assertEquals("https://calls.okcdn.ru/fb.do", transport.requests[3].url)
        assertEquals("https://calls.okcdn.ru/fb.do", transport.requests[4].url)
        assertEquals("application/json", transport.requests[0].contentType)
        assertEquals("application/x-www-form-urlencoded", transport.requests[1].contentType)
        assertEquals("application/json", transport.requests[2].contentType)
        assertEquals("application/x-www-form-urlencoded", transport.requests[3].contentType)
        assertEquals("application/x-www-form-urlencoded", transport.requests[4].contentType)

        val startSession = transport.requests[1].body
        assertTrue("a=$GUEST_TOKEN" in startSession)
        assertTrue("ts=12345" in startSession)
        assertTrue(FAKE_AIMSID in transport.requests[2].body)

        val sessionDataEncoded = transport.requests[3].body
            .split('&')
            .first { it.startsWith("session_data=") }
            .removePrefix("session_data=")
        val sessionData = kotlinx.serialization.json.Json.parseToJsonElement(
            URLDecoder.decode(sessionDataEncoded, Charsets.UTF_8.name()),
        ).jsonObject
        assertEquals(1.1, sessionData.getValue("client_version").jsonPrimitive.doubleOrNull)
        assertEquals("SDK_JS", sessionData.getValue("client_type").jsonPrimitive.content)
        assertEquals(3, sessionData.getValue("version").jsonPrimitive.content.toInt())

        assertTrue("session_key=$SESSION_KEY" in transport.requests[4].body)
        assertTrue("anonymToken=$CALL_TOKEN" in transport.requests[4].body)
        assertTrue(outcome is HarvestOutcome.Success)
        val success = outcome as HarvestOutcome.Success
        assertEquals(listOf("turn:192.0.2.1:19302"), success.credential.urls)
        assertEquals("4102444800:user", success.credential.username)
        assertEquals(TURN_CREDENTIAL, success.credential.credential)
        assertEquals(4_102_444_800L, success.credential.expiresAtEpochSec)
    }

    @Test
    fun `guest api error stops the chain`() = runBlocking {
        val transport = ScriptedTransport(
            listOf { HarvestHttpReply(200, """{"status":{"code":40300},"results":{"token":"$GUEST_TOKEN"}}""") },
        )

        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertEquals(HarvestOutcome.Failure.ChainBroken("auth-guest", "api-error-40300"), outcome)
        assertEquals(1, transport.requests.size)
        assertNoSecretMaterial(outcome)
    }

    @Test
    fun `anti bot marker in wim response is classified`() = runBlocking {
        val transport = ScriptedTransport(
            listOf(
                { guestReply() },
                { HarvestHttpReply(200, "please solve this captcha") },
            ),
        )

        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertEquals(HarvestOutcome.Failure.AntiBot("wim-start-session: challenge-response"), outcome)
        assertNoSecretMaterial(outcome)
    }

    @Test
    fun `only calls okcdn hosts are acceptable api servers`() = runBlocking {
        listOf(
            "https://evil.example.com/",
            "http://calls.okcdn.ru/",
            "https://x.okcdn.ru.evil.com/",
        ).forEach { apiServer ->
            val transport = transportThroughCallToken(apiServer)
            val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)
            assertEquals(
                HarvestOutcome.Failure.ChainBroken("okcalls-auth-token", "unexpected-api-server"),
                outcome,
            )
            assertEquals(3, transport.requests.size)
            assertNoSecretMaterial(outcome)
        }
    }

    @Test
    fun `non successful http status is a network failure`() = runBlocking {
        val transport = ScriptedTransport(
            listOf(
                { guestReply() },
                { HarvestHttpReply(503, "unavailable") },
            ),
        )

        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertEquals(HarvestOutcome.Failure.Network("wim-start-session: http-503"), outcome)
        assertNoSecretMaterial(outcome)
    }

    @Test
    fun `io exception is reduced to its exception class`() = runBlocking {
        val transport = ScriptedTransport(
            listOf { throw UnknownHostException("secret-host") },
        )

        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertEquals(HarvestOutcome.Failure.Network("auth-guest: UnknownHostException"), outcome)
        assertNoSecretMaterial(outcome)
    }

    @Test
    fun `start conversation api errors mirror webview classification`() = runBlocking {
        val captchaTransport = transportThroughAnonymLogin(
            HarvestHttpReply(200, """{"error_code":14,"error_msg":"Captcha required"}"""),
        )
        val captchaOutcome = HttpVkTurnHarvester(captchaTransport).harvest(context, 15_000)
        assertEquals(
            HarvestOutcome.Failure.AntiBot("start-conversation: challenge-response"),
            captchaOutcome,
        )
        assertNoSecretMaterial(captchaOutcome)

        val plainTransport = transportThroughAnonymLogin(
            HarvestHttpReply(200, """{"error_code":1114,"error_msg":"opaque failure"}"""),
        )
        val plainOutcome = HttpVkTurnHarvester(plainTransport).harvest(context, 15_000)
        assertEquals(
            HarvestOutcome.Failure.ChainBroken("start-conversation", "api-error-1114"),
            plainOutcome,
        )
        assertNoSecretMaterial(plainOutcome)
    }

    @Test
    fun `malformed json is classified with length only`() = runBlocking {
        val transport = ScriptedTransport(
            listOf { HarvestHttpReply(200, "not-json-$GUEST_TOKEN") },
        )

        val outcome = HttpVkTurnHarvester(transport).harvest(context, 15_000)

        assertTrue(outcome is HarvestOutcome.Failure.ChainBroken)
        val failure = outcome as HarvestOutcome.Failure.ChainBroken
        assertEquals("auth-guest", failure.stage)
        assertTrue(failure.detail.startsWith("malformed-json length="))
        assertNoSecretMaterial(outcome)
    }

    @Test
    fun `overall timeout interrupts a blocking transport`() = runBlocking {
        val transport = ScriptedTransport(
            listOf {
                Thread.sleep(5_000)
                guestReply()
            },
        )

        val started = System.nanoTime()
        val outcome = HttpVkTurnHarvester(transport).harvest(context, 200)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals(HarvestOutcome.Failure.Timeout("auth-guest"), outcome)
        assertTrue("timeout took ${elapsedMs}ms", elapsedMs < 2_500)
        assertNoSecretMaterial(outcome)
    }

    private fun happyTransport(apiServer: String = "https://calls.okcdn.ru/"): ScriptedTransport =
        transportThroughAnonymLogin(HarvestHttpReply(200, turnReply()), apiServer)

    private fun transportThroughCallToken(apiServer: String): ScriptedTransport = ScriptedTransport(
        listOf(
            { guestReply() },
            { wimReply() },
            { callTokenReply(apiServer) },
        ),
    )

    private fun transportThroughAnonymLogin(
        finalReply: HarvestHttpReply,
        apiServer: String = "https://calls.okcdn.ru/",
    ): ScriptedTransport = ScriptedTransport(
        listOf(
            { guestReply() },
            { wimReply() },
            { callTokenReply(apiServer) },
            { HarvestHttpReply(200, """{"session_key":"$SESSION_KEY"}""") },
            { finalReply },
        ),
    )

    private fun guestReply(): HarvestHttpReply = HarvestHttpReply(
        200,
        """{"status":{"code":20000},"results":{"token":"$GUEST_TOKEN","ts":12345}}""",
    )

    private fun wimReply(): HarvestHttpReply = HarvestHttpReply(
        200,
        """{"response":{"statusCode":200,"data":{"aimsid":"$FAKE_AIMSID"}}}""",
    )

    private fun callTokenReply(apiServer: String): HarvestHttpReply = HarvestHttpReply(
        200,
        """{"status":{"code":20000},"results":{"token":"$CALL_TOKEN","apiServer":"$apiServer"}}""",
    )

    private fun turnReply(): String =
        """{"turn_server":{"urls":["turn:192.0.2.1:19302"],"username":"4102444800:user","credential":"$TURN_CREDENTIAL"}}"""

    private fun assertNoSecretMaterial(outcome: HarvestOutcome) {
        val text = outcome.toString()
        listOf(GUEST_TOKEN, FAKE_AIMSID, CALL_TOKEN, SESSION_KEY, TURN_CREDENTIAL, "secret-host").forEach { secret ->
            assertTrue("failure material leaked", secret !in text)
        }
    }

    private companion object {
        const val GUEST_TOKEN = "fakeGuestToken123456"
        const val FAKE_AIMSID = "fakeAimsid123456"
        const val CALL_TOKEN = "fakeCallToken123456"
        const val SESSION_KEY = "fakeSessionKey123456"
        const val TURN_CREDENTIAL = "fakeTurnCredential123456"
    }
}
