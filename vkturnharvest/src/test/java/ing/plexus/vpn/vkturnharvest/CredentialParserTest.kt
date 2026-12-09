package ing.plexus.vpn.vkturnharvest

import ing.plexus.vpn.vkturnharvest.internal.CredentialParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialParserTest {
    @Test
    fun `parses creation answer turn server`() {
        val body = """
            {"client_type":"SDK_JS","id":123,"join_link":"opaque","turn_server":{"urls":["turn:95.163.34.140:19302","turn:95.163.34.145:19302"],"username":"1796833348:abcdef","credential":"credential-value"}}
        """.trimIndent()

        val result = CredentialParser.parseStartConversation(body, harvestedAtEpochSec = 1796804548)

        assertTrue(result is CredentialParser.Result.Parsed)
        val credential = (result as CredentialParser.Result.Parsed).credential
        assertEquals(listOf("turn:95.163.34.140:19302", "turn:95.163.34.145:19302"), credential.urls)
        assertEquals("1796833348:abcdef", credential.username)
        assertEquals("credential-value", credential.credential)
        assertEquals(1796833348L, credential.expiresAtEpochSec)
        assertEquals(1796804548L, credential.harvestedAtEpochSec)
    }

    @Test
    fun `rejects missing turn server without exposing response material`() {
        val result = CredentialParser.parseStartConversation("""{"id":123,"token":"secret-like-value"}""", 1L)

        assertTrue(result is CredentialParser.Result.Malformed)
        val reason = (result as CredentialParser.Result.Malformed).reason
        assertTrue(reason.startsWith("missing-turn-server length="))
        assertTrue("secret-like-value" !in reason)
    }

    @Test
    fun `rejects username without expiry prefix`() {
        val body = """{"turn_server":{"urls":["turn:95.163.34.140:19302"],"username":"abcdef","credential":"credential-value"}}"""

        val result = CredentialParser.parseStartConversation(body, 1L)

        assertTrue(result is CredentialParser.Result.Malformed)
        assertEquals("missing-username-expiry-prefix", (result as CredentialParser.Result.Malformed).reason)
    }

    @Test
    fun `rejects malformed url shape`() {
        val body = """{"turn_server":{"urls":["http://example.invalid"],"username":"1796833348:abcdef","credential":"credential-value"}}"""

        val result = CredentialParser.parseStartConversation(body, 1L)

        assertTrue(result is CredentialParser.Result.Malformed)
        assertTrue((result as CredentialParser.Result.Malformed).reason.startsWith("unexpected-turn-url-shape"))
    }

    @Test
    fun `maps captcha api error to challenge classification`() {
        val result = CredentialParser.parseStartConversation(
            """{"error_code":14,"error_msg":"Captcha challenge required"}""",
            1L,
        )

        assertTrue(result is CredentialParser.Result.ApiError)
        assertEquals("challenge-response error=14", (result as CredentialParser.Result.ApiError).classification)
    }

    @Test
    fun `does not copy unknown api error text`() {
        val result = CredentialParser.parseStartConversation(
            """{"error_code":1114,"error_msg":"opaque credential-like echo"}""",
            1L,
        )

        assertTrue(result is CredentialParser.Result.ApiError)
        assertEquals("api-error-1114", (result as CredentialParser.Result.ApiError).classification)
    }
}
