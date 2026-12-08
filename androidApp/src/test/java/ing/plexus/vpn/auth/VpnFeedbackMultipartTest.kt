package ing.plexus.vpn.auth

import org.junit.Assert.assertTrue
import org.junit.Test

class VpnFeedbackMultipartTest {
    @Test
    fun `feedback multipart carries text and optional diagnostics`() {
        val body = feedbackMultipartBody(
            text = "Feedback äöü",
            diagnostics = "diagnostic-line".encodeToByteArray(),
            boundary = "test-boundary",
        )

        assertTrue(body.contentType == "multipart/form-data; boundary=test-boundary")
        val payload = body.bytes.decodeToString()
        assertTrue(payload.contains("--test-boundary\r\n"))
        assertTrue(payload.contains("Content-Disposition: form-data; name=\"text\"\r\n\r\nFeedback äöü\r\n"))
        assertTrue(payload.contains("Content-Disposition: form-data; name=\"diagnostics\"; filename=\"plexus-vpn-diagnostics.txt\"\r\n"))
        assertTrue(payload.contains("Content-Type: text/plain\r\n\r\ndiagnostic-line\r\n"))
        assertTrue(payload.endsWith("--test-boundary--\r\n"))
    }

    @Test
    fun `feedback multipart omits diagnostics when not requested`() {
        val body = feedbackMultipartBody("plain", null, boundary = "test-boundary")
        val payload = body.bytes.decodeToString()

        assertTrue(payload.contains("name=\"text\""))
        assertTrue(!payload.contains("name=\"diagnostics\""))
    }

    @Test
    fun `feedback multipart carries screenshots as files`() {
        val body = feedbackMultipartBody(
            text = "plain",
            diagnostics = null,
            images = listOf(FeedbackImagePart("screen.png", "image/png", byteArrayOf(1, 2))),
            boundary = "test-boundary",
        )
        val payload = body.bytes.decodeToString()

        assertTrue(payload.contains("Content-Disposition: form-data; name=\"files\"; filename=\"screen.png\""))
        assertTrue(payload.contains("Content-Type: image/png"))
    }
}
