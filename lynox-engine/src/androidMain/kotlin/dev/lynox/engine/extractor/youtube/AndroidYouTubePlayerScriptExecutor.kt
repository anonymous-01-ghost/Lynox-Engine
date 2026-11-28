package dev.lynox.engine.extractor.youtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Android JavaScript runtime owned and shipped by Lynox Engine.
 * The extractor logic and player-script discovery stay in the library;
 * this class only provides the platform execution primitive.
 */
class AndroidYouTubePlayerScriptExecutor(
    context: Context
) : YouTubePlayerScriptExecutor, AutoCloseable {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val executionMutex = Mutex()
    private var webView: WebView? = null
    private var loadedScript: String? = null

    override suspend fun execute(playerScript: String, expression: String): String {
        executionMutex.lock()
        try {
            return withContext(Dispatchers.Main.immediate) {
                val view = getOrCreateWebView()
                if (loadedScript != playerScript) {
                    val encoded = Base64.encodeToString(
                        playerScript.toByteArray(Charsets.UTF_8),
                        Base64.NO_WRAP
                    )
                    val loaded = evaluate(
                        view,
                        "(function(){(0,eval)(atob('" + encoded + "'));return true;})()"
                    )
                    if (loaded != "true") {
                        reset(view)
                        throw IllegalStateException("Could not initialize YouTube player script")
                    }
                    loadedScript = playerScript
                }
                val raw = evaluate(view, expression)
                val decoded = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                decoded?.takeIf(String::isNotBlank)
                    ?: throw IllegalStateException("YouTube player transform returned invalid output")
            }
        } finally {
            executionMutex.unlock()
        }
    }

    private suspend fun getOrCreateWebView(): WebView {
        synchronized(lock) { webView }?.let { return it }
        val created = WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.blockNetworkLoads = true
        }
        synchronized(lock) { webView = created }
        try {
            withTimeout(20_000L) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    created.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                    }
                    continuation.invokeOnCancellation { mainHandler.post { reset(created) } }
                    created.loadDataWithBaseURL(
                        "https://www.youtube.com/",
                        "<!doctype html><html><body></body></html>",
                        "text/html",
                        "UTF-8",
                        null
                    )
                }
            }
        } catch (error: Exception) {
            reset(created)
            throw error
        }
        return created
    }

    private suspend fun evaluate(view: WebView, expression: String): String =
        withTimeout(30_000L) {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { mainHandler.post { reset(view) } }
                view.evaluateJavascript(expression) { result ->
                    if (!continuation.isActive) return@evaluateJavascript
                    if (result.isNullOrBlank() || result == "null") {
                        continuation.resumeWithException(
                            IllegalStateException("JavaScript evaluation returned no result")
                        )
                    } else continuation.resume(result)
                }
            }
        }

    private fun reset(view: WebView) {
        synchronized(lock) {
            if (webView === view) {
                webView = null
                loadedScript = null
            }
        }
        runCatching { view.stopLoading(); view.destroy() }
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = webView
            webView = null
            loadedScript = null
            value
        } ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) reset(current)
        else mainHandler.post { reset(current) }
    }
}