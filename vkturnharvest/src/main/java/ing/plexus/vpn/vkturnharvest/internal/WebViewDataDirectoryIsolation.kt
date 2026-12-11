package ing.plexus.vpn.vkturnharvest.internal

import android.os.Build
import android.webkit.WebView

internal object WebViewDataDirectoryIsolation {
    private val lock = Any()
    private var initialized = false
    private var unavailable = false

    fun ensure() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        synchronized(lock) {
            if (initialized) return
            if (unavailable) throw WebViewIsolationException()
            try {
                WebView.setDataDirectorySuffix("vkturnharvest")
                initialized = true
            } catch (_: IllegalStateException) {
                unavailable = true
                throw WebViewIsolationException()
            } catch (_: RuntimeException) {
                unavailable = true
                throw WebViewIsolationException()
            }
        }
    }
}

internal class WebViewIsolationException : Exception("isolated WebView data directory unavailable")
