package ing.plexus.vpn.vkturnharvest.internal

import android.util.Log

import android.webkit.JavascriptInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class HarvestBridge(
    private val startedNanos: Long,
    private val expectedToken: String,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val responseBodies = ConcurrentHashMap<String, String>()
    private val terminal = CompletableDeferred<Terminal>()
    private val progress = CompletableDeferred<Unit>()

    val currentStage = AtomicReference("webapp-load")
    val chainScriptStarted = AtomicBoolean(false)

    @Volatile
    var onDomReady: (() -> Unit)? = null

    @Volatile
    var onDocumentStart: (() -> Unit)? = null

    sealed interface Terminal {
        data object Complete : Terminal
        data class Failure(val kind: String, val stage: String, val detail: String) : Terminal
        data class AntiBot(val stage: String, val detail: String) : Terminal
    }

    @JavascriptInterface
    fun onMessage(raw: String) {
        val message = try {
            json.decodeFromString(BridgeMessage.serializer(), raw)
        } catch (_: Exception) {
            return
        }
        if (message.token != expectedToken) return
        noteProgress()
        when (message.type) {
            "stage" -> message.stage?.let { stage ->
                val cleanStage = clean(stage, 48)
                currentStage.set(cleanStage)
                Log.d(TAG, "stage=" + cleanStage + " t=+" + (System.nanoTime() - startedNanos) / 1_000_000L + "ms")
                if (cleanStage == "webapp-document-start") {
                    runCatching { onDocumentStart?.invoke() }
                }
                if (cleanStage == "chain-script-start") {
                    chainScriptStarted.set(true)
                }
            }
            "api" -> {
                val stage = message.stage?.let { clean(it, 48) } ?: return
                val body = message.body.orEmpty().take(MAX_BODY_CHARS)
                responseBodies[stage] = body
            }
            "domReady" -> runCatching { onDomReady?.invoke() }
            "antiBot" -> terminal.complete(
                Terminal.AntiBot(
                    stage = clean(message.stage ?: "unknown", 48),
                    detail = clean(message.detail ?: "challenge-detected", 160),
                ),
            )
            "failure" -> terminal.complete(
                Terminal.Failure(
                    kind = clean(message.kind ?: "chain", 32),
                    stage = clean(message.stage ?: "unknown", 48),
                    detail = clean(message.detail ?: "unspecified", 160),
                ),
            )
            "complete" -> terminal.complete(Terminal.Complete)
        }
    }

    fun reportStage(stage: String) {
        currentStage.set(clean(stage, 48))
        noteProgress()
    }

    fun reportNetworkFailure(stage: String, detail: String) {
        noteProgress()
        terminal.complete(Terminal.Failure("network", clean(stage, 48), clean(detail, 160)))
    }

    fun reportChainBroken(stage: String, detail: String) {
        noteProgress()
        terminal.complete(Terminal.Failure("chain", clean(stage, 48), clean(detail, 160)))
    }

    suspend fun awaitProgress() {
        progress.await()
    }

    suspend fun awaitTerminal(): Terminal = terminal.await()

    private fun noteProgress() {
        progress.complete(Unit)
    }

    fun responseBody(stage: String): String? = responseBodies[stage]

    private fun clean(value: String, maxChars: Int): String = value
        .filterNot(Char::isISOControl)
        .take(maxChars)
        .ifBlank { "unspecified" }

    private companion object {
        const val MAX_BODY_CHARS = 256 * 1024
    }
}

@Serializable
private data class BridgeMessage(
    val token: String,
    val type: String,
    val stage: String? = null,
    val status: Int? = null,
    val body: String? = null,
    val kind: String? = null,
    val detail: String? = null,
)

private const val TAG = "VkTurnHarvest"
