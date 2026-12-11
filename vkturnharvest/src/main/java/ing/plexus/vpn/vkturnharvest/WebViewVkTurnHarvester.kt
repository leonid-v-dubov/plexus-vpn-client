package ing.plexus.vpn.vkturnharvest

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import ing.plexus.vpn.vkturnharvest.internal.CredentialParser
import ing.plexus.vpn.vkturnharvest.internal.HarvestBridge
import ing.plexus.vpn.vkturnharvest.internal.HarvestScripts
import ing.plexus.vpn.vkturnharvest.internal.WebViewDataDirectoryIsolation
import ing.plexus.vpn.vkturnharvest.internal.WebViewIsolationException
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class WebViewVkTurnHarvester : VkTurnHarvester {
    override suspend fun harvest(context: Context, timeoutMs: Long): HarvestOutcome = harvestMutex.withLock {
        val startedNanos = System.nanoTime()
        try {
            withContext(Dispatchers.Main) {
                harvestOnMain(
                    context = context.applicationContext ?: context,
                    timeoutMs = timeoutMs.coerceAtLeast(1L),
                    startedNanos = startedNanos,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            HarvestOutcome.Failure.ChainBroken("harvester-runtime", "unexpected-exception")
        }
    }

    private suspend fun harvestOnMain(
        context: Context,
        timeoutMs: Long,
        startedNanos: Long,
    ): HarvestOutcome {
        val token = UUID.randomUUID().toString()
        val bridgeName = "PlexusVkTurn" + UUID.randomUUID().toString().replace("-", "")
        val bridge = HarvestBridge(startedNanos, token)
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null
        var scriptHandler: ScriptHandler? = null

        try {
            WebViewDataDirectoryIsolation.ensure()
            val createdWebView = WebView(context)
            webView = createdWebView
            configure(createdWebView)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(
                    createdWebView,
                    bridgeName,
                    setOf(WEBAPP_ORIGIN),
                    object : WebViewCompat.WebMessageListener {
                        override fun onPostMessage(
                            view: WebView,
                            message: WebMessageCompat,
                            sourceOrigin: Uri,
                            isMainFrame: Boolean,
                            replyProxy: JavaScriptReplyProxy,
                        ) {
                            message.data?.let(bridge::onMessage)
                        }
                    },
                )
            } else {
                createdWebView.addJavascriptInterface(bridge, bridgeName)
            }

            val hookScript = HarvestScripts.hook(bridgeName, token)
            val documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            if (documentStartSupported) {
                scriptHandler = WebViewCompat.addDocumentStartJavaScript(
                    createdWebView,
                    hookScript,
                    setOf(WEBAPP_ORIGIN),
                )
            }

            fun startChain() {
                if (bridge.chainScriptStarted.get()) return
                bridge.currentStage.set("chain-bootstrap")
                createdWebView.evaluateJavascript(HarvestScripts.chain(bridgeName, token), null)
            }

            bridge.onDocumentStart = {
                mainHandler.postDelayed({ startChain() }, DOCUMENT_START_CHAIN_DELAY_MS)
            }
            bridge.onDomReady = {
                mainHandler.post { startChain() }
            }

            createdWebView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (url != null && isAllowedMainFrameNavigation(Uri.parse(url))) {
                        bridge.reportStage("webapp-started")
                        if (!documentStartSupported) {
                            view?.evaluateJavascript(hookScript, null)
                        }
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && isAllowedMainFrameNavigation(Uri.parse(url))) {
                        bridge.reportStage("webapp-finished")
                        startChain()
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                    !isAllowedMainFrameNavigation(request?.url)

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        bridge.reportNetworkFailure("webapp-load", "webapp-error-" + (error?.errorCode ?: 0))
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request?.isForMainFrame == true) {
                        bridge.reportNetworkFailure("webapp-load", "webapp-http-" + (errorResponse?.statusCode ?: 0))
                    }
                }

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel()
                    bridge.reportNetworkFailure("webapp-load", "ssl-error")
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    bridge.reportChainBroken("webview-runtime", "render-process-gone")
                    return true
                }
            }
            createdWebView.webChromeClient = WebChromeClient()

            clearBrowserState(createdWebView)
            createdWebView.onResume()
            createdWebView.resumeTimers()
            createdWebView.visibility = View.VISIBLE
            createdWebView.measure(
                View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY),
            )
            createdWebView.layout(0, 0, 1, 1)
            createdWebView.loadUrl(WEBAPP_URL)
            mainHandler.postDelayed({ startChain() }, CHAIN_FALLBACK_DELAY_MS)

            val terminal = withTimeoutOrNull(timeoutMs) {
                bridge.awaitTerminal()
            }
            return if (terminal == null) {
                HarvestOutcome.Failure.Timeout(bridge.currentStage.get())
            } else {
                terminalToOutcome(terminal, bridge, startedNanos)
            }
        } catch (_: WebViewIsolationException) {
            return HarvestOutcome.Failure.ChainBroken("webview-init", "isolated-datadir-unavailable")
        } finally {
            runCatching { scriptHandler?.remove() }
            webView?.let { destroyWebView(it, bridgeName) }
            runCatching { clearBrowserState(webView) }
        }
    }

    private fun configure(webView: WebView) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setSupportMultipleWindows(false)
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.mediaPlaybackRequiresUserGesture = true
        settings.setGeolocationEnabled(false)
    }

    private fun terminalToOutcome(
        terminal: HarvestBridge.Terminal,
        bridge: HarvestBridge,
        startedNanos: Long,
    ): HarvestOutcome = when (terminal) {
        is HarvestBridge.Terminal.AntiBot -> HarvestOutcome.Failure.AntiBot(
            terminal.stage + ": " + terminal.detail,
        )
        is HarvestBridge.Terminal.Failure -> when (terminal.kind) {
            "network" -> HarvestOutcome.Failure.Network(terminal.stage + ": " + terminal.detail)
            else -> HarvestOutcome.Failure.ChainBroken(terminal.stage, terminal.detail)
        }
        HarvestBridge.Terminal.Complete -> {
            val body = bridge.responseBody("start-conversation")
            if (body == null) {
                HarvestOutcome.Failure.ChainBroken("start-conversation", "response-body-missing")
            } else {
                when (
                    val parsed = CredentialParser.parseStartConversation(
                        body = body,
                        harvestedAtEpochSec = System.currentTimeMillis() / 1000L,
                    )
                ) {
                    is CredentialParser.Result.Parsed -> HarvestOutcome.Success(
                        credential = parsed.credential,
                        elapsedMs = elapsedMs(startedNanos),
                    )
                    is CredentialParser.Result.ApiError -> if ("challenge" in parsed.classification) {
                        HarvestOutcome.Failure.AntiBot("start-conversation: " + parsed.classification)
                    } else {
                        HarvestOutcome.Failure.ChainBroken("start-conversation", parsed.classification)
                    }
                    is CredentialParser.Result.Malformed -> HarvestOutcome.Failure.ChainBroken(
                        "start-conversation",
                        parsed.reason,
                    )
                }
            }
        }
    }

    private fun elapsedMs(startedNanos: Long): Long = ((System.nanoTime() - startedNanos) / 1_000_000L)

    private fun isAllowedMainFrameNavigation(uri: Uri?): Boolean {
        val host = uri?.host ?: return false
        return uri.scheme == "https" && (host == "myteam.mail.ru" || host.endsWith(".myteam.mail.ru"))
    }

    private fun destroyWebView(webView: WebView, bridgeName: String) {
        runCatching { webView.stopLoading() }
        runCatching { webView.removeJavascriptInterface(bridgeName) }
        runCatching { webView.destroy() }
    }

    private suspend fun clearBrowserState(webView: WebView?) {
        runCatching { webView?.clearCache(true) }
        runCatching { webView?.clearFormData() }
        runCatching { webView?.clearHistory() }
        runCatching { WebStorage.getInstance().deleteAllData() }
        clearCookies()
    }

    private suspend fun clearCookies() {
        withTimeoutOrNull(1_000L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    CookieManager.getInstance().removeAllCookies {
                        runCatching { CookieManager.getInstance().flush() }
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
    }

    private companion object {
        const val WEBAPP_ORIGIN = "https://myteam.mail.ru"
        const val WEBAPP_URL = "https://myteam.mail.ru/webim/vkcalls.html?saas=1"
        const val DOCUMENT_START_CHAIN_DELAY_MS = 250L
        const val CHAIN_FALLBACK_DELAY_MS = 1_200L
        val harvestMutex = Mutex()
    }
}
