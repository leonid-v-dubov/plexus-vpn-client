package ing.plexus.vpn.feedback

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import ing.plexus.vpn.auth.FeedbackImagePart
import ing.plexus.vpn.auth.VpnAuthClient
import ing.plexus.vpn.diagnostics.DiagnosticLog
import ing.plexus.vpn.ui.FeedbackScreenshotUiState
import ing.plexus.vpn.ui.FeedbackSendError
import ing.plexus.vpn.ui.FeedbackUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the feedback form: draft text, screenshot attachments (validation,
 *  previews, caps) and the submit pipeline with diagnostics bundling. The
 *  activity keeps the system image picker and the sign-in flow; everything
 *  else — size/type validation, sampling decode, error mapping — lives here
 *  so the submit pipeline is testable without a UI. */
class FeedbackController(
    private val scope: CoroutineScope,
    private val contentResolver: ContentResolver,
    private val diagnosticLog: DiagnosticLog,
    private val authClient: VpnAuthClient,
    private val authSignedIn: () -> Boolean,
    private val onAuthStateRefresh: () -> Unit,
    private val versionName: String,
    private val versionCode: Int,
    private val androidApiLevel: Int,
) {

    var state by mutableStateOf(FeedbackUiState())
        private set

    fun setAuthenticated(authenticated: Boolean) {
        if (state.authenticated != authenticated) {
            state = state.copy(authenticated = authenticated)
        }
    }

    fun clearSignInRequiredError() {
        if (state.error == FeedbackSendError.SignInRequired) {
            state = state.copy(error = null)
        }
    }

    fun setText(value: String) {
        state = state.copy(
            text = value.take(FeedbackMaxUserChars),
            error = null,
        )
    }

    fun setAttachDiagnostics(enabled: Boolean) {
        state = state.copy(attachDiagnostics = enabled, error = null)
    }

    val canAddScreenshots: Boolean
        get() = !state.sending && state.screenshots.size < FeedbackMaxScreenshots

    fun addScreenshots(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val existing = state.screenshots.map { it.id }.toSet()
            val available = FeedbackMaxScreenshots - state.screenshots.size
            val additions = withContext(Dispatchers.IO) {
                uris.filter { it.toString() !in existing }.take(available).mapNotNull { uri ->
                    runCatching {
                        var name = "screenshot"
                        var size = 0L
                        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let {
                                    name = cursor.getString(it) ?: name
                                }
                                cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let {
                                    size = cursor.getLong(it)
                                }
                            }
                        }
                        val mime = contentResolver.getType(uri).orEmpty()
                        if (!mime.startsWith("image/") || size > FeedbackMaxScreenshotBytes) null else {
                            FeedbackScreenshotUiState(uri.toString(), name.substringAfterLast('/'), size, decodePreview(uri))
                        }
                    }.getOrNull()
                }
            }
            if (additions.isNotEmpty()) {
                state = state.copy(screenshots = state.screenshots + additions, error = null)
            }
        }
    }

    private fun decodePreview(uri: Uri): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        if (largest <= 0) return null
        var sample = 1
        while (largest / (sample * 2) >= 192) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
    }.getOrNull()

    fun removeScreenshot(id: String) {
        state = state.copy(
            screenshots = state.screenshots.filterNot { it.id == id },
            error = null,
        )
    }

    fun send() {
        val text = state.text.trim()
        if (text.isBlank() || state.sending) return
        if (!authSignedIn()) {
            state = state.copy(error = FeedbackSendError.SignInRequired)
            return
        }
        val attachDiagnostics = state.attachDiagnostics
        state = state.copy(sending = true, sent = false, error = null)
        diagnosticLog.basic("feedback.submit.started", "diagnostics" to attachDiagnostics)
        scope.launch {
            val diagnostics = if (attachDiagnostics) {
                withContext(Dispatchers.IO) { diagnosticLog.exportBytes() }
            } else {
                null
            }
            if (attachDiagnostics && diagnostics == null) {
                diagnosticLog.basic("feedback.submit.failed", "stage" to "diagnostics")
                state = state.copy(sending = false, error = FeedbackSendError.Network)
                return@launch
            }
            val images = withContext(Dispatchers.IO) {
                state.screenshots.mapNotNull { screenshot ->
                    runCatching {
                        val uri = Uri.parse(screenshot.id)
                        val mime = contentResolver.getType(uri).orEmpty()
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        if (!mime.startsWith("image/") || bytes == null || bytes.isEmpty() || bytes.size > FeedbackMaxScreenshotBytes) {
                            null
                        } else {
                            FeedbackImagePart(screenshot.name, mime, bytes)
                        }
                    }.getOrNull()
                }
            }
            if (images.size != state.screenshots.size) {
                state = state.copy(sending = false, error = FeedbackSendError.Network)
                return@launch
            }
            val body = buildString {
                append(text)
                append("\n\n---\nPlexus VPN Android ")
                append(versionName)
                append(" (")
                append(versionCode)
                append(")\nAndroid API ")
                append(androidApiLevel)
            }
            val result = withContext(Dispatchers.IO) {
                authClient.submitFeedback(body, diagnostics, images)
            }
            onAuthStateRefresh()
            diagnosticLog.basic(
                "feedback.submit.finished",
                "result" to result.javaClass.simpleName,
                "diagnosticsBytes" to (diagnostics?.size ?: 0),
                "screenshots" to images.size,
            )
            state = when (result) {
                VpnAuthClient.FeedbackResult.Success -> state.copy(
                    text = "",
                    screenshots = emptyList(),
                    sending = false,
                    sent = true,
                    error = null,
                )
                VpnAuthClient.FeedbackResult.RateLimited -> state.copy(
                    sending = false,
                    error = FeedbackSendError.RateLimited,
                )
                VpnAuthClient.FeedbackResult.Unauthorized -> state.copy(
                    sending = false,
                    error = FeedbackSendError.SignInRequired,
                )
                VpnAuthClient.FeedbackResult.Failed -> state.copy(
                    sending = false,
                    error = FeedbackSendError.Network,
                )
            }
        }
    }

    companion object {
        const val FeedbackMaxUserChars = 3500
        const val FeedbackMaxScreenshots = 5
        const val FeedbackMaxScreenshotBytes = 8L * 1024 * 1024
    }
}
