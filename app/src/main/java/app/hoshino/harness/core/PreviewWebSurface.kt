package app.hoshino.harness.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import app.hoshino.harness.core.OfflineRender.Frame
import app.hoshino.harness.core.OfflineRender.Geometry
import app.hoshino.harness.core.OfflineRender.DOCUMENT
import app.hoshino.harness.core.OfflineRender.HTML_PROBE
import app.hoshino.harness.core.OfflineRender.RenderGone
import app.hoshino.harness.core.OfflineRender.LocalClick
import app.hoshino.harness.core.OfflineRender.parseGeometry

internal object PreviewWebSurface {
    suspend fun render(context: Context, bytes: ByteArray, svg: Boolean, width: Int, height: Int, screenshot: Boolean, click: LocalClick?): Frame? =
        withContext(Dispatchers.Main) {
            withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine { continuation ->
                    val view = WebView(context)
                    // Give the script-enabled harness its own throwaway origin; it must not share page data with other previews.
                    val domain = if (click != null) "preview-${UUID.randomUUID()}.invalid" else "appassets.androidplatform.net"
                    val frame = "https://$domain$DOCUMENT"
                    val errors = java.util.concurrent.atomic.AtomicInteger()
                    val blocked = java.util.concurrent.atomic.AtomicInteger()
                    var clickPassed: Boolean? = null
                    val scriptPolicy = if (click != null) "script-src 'unsafe-inline'; " else ""
                    val loader = WebViewAssetLoader.Builder().setDomain(domain).addPathHandler("/preview/") { path ->
                        if (path != "document") null else WebResourceResponse(
                            if (svg) "image/svg+xml" else "text/html", "UTF-8", 200, "OK",
                            mapOf(
                                "Content-Security-Policy" to "default-src 'none'; ${scriptPolicy}img-src data:; style-src 'unsafe-inline'; font-src data:; form-action 'none'; base-uri 'none'; frame-src 'none'; worker-src 'none'; connect-src 'none' ",
                                "X-Content-Type-Options" to "nosniff",
                            ),
                            ByteArrayInputStream(bytes),
                        )
                    }.build()
                    var closed = false
                    fun cleanup() {
                        if (closed) return
                        closed = true
                        view.stopLoading()
                        view.destroy()
                    }
                    view.settings.apply {
                        // Only Hoshino's own geometry probe runs: the CSP (default-src 'none') blocks every page script.
                        javaScriptEnabled = !svg
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        blockNetworkLoads = true
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                    }
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                    view.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                                errors.updateAndGet { (it + 1).coerceAtMost(999) }
                            return true
                        }
                    }
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            blocked.updateAndGet { (it + 1).coerceAtMost(999) }
                            return true
                        }
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                            if (request.url.toString() == frame) loader.shouldInterceptRequest(Uri.parse(frame)) ?: empty()
                            else {
                                if (request.url.scheme != "data") blocked.updateAndGet { (it + 1).coerceAtMost(999) }
                                empty()
                            }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (closed || url != frame) return
                            var probe = Geometry(emptyList())
                            if (!screenshot && !svg && click == null) {
                                view.evaluateJavascript(HTML_PROBE) { raw ->
                                    if (closed || !continuation.isActive) return@evaluateJavascript
                                    val geometry = parseGeometry(raw)
                                    cleanup()
                                    continuation.resume(Frame(null, geometry))
                                }
                                return
                            }
                            val snapshot = { view.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (closed || !continuation.isActive) return
                                    if (!screenshot) {
                                        cleanup()
                                        continuation.resume(Frame(null, probe, errors.get(), blocked.get(), clickPassed))
                                        return
                                    }
                                    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                    try {
                                        view.draw(Canvas(image))
                                    } catch (failure: Exception) {
                                        image.recycle()
                                        cleanup()
                                        continuation.resumeWithException(failure)
                                        return
                                    }
                                    cleanup()
                                    continuation.resume(Frame(image, probe, errors.get(), blocked.get(), clickPassed)) { _, value, _ -> value.image?.recycle() }
                                }
                            }) }
                            val measure = {
                                if (svg) snapshot() else view.evaluateJavascript(HTML_PROBE) { raw ->
                                    probe = parseGeometry(raw)
                                    if (!closed) snapshot()
                                }
                            }
                            if (click == null) measure()
                            else view.evaluateJavascript(click.script()) { state ->
                                if (!closed) {
                                    if (state != JSONObject.quote("clicked")) { clickPassed = false; measure() }
                                    else Handler(Looper.getMainLooper()).postDelayed({
                                        if (!closed) view.evaluateJavascript(click.assertion()) { raw ->
                                            if (!closed) { clickPassed = raw == "true"; measure() }
                                        }
                                    }, 240)
                                }
                            }
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            cleanup()
                            if (continuation.isActive) continuation.resumeWithException(RenderGone())
                            return true
                        }
                    }
                    continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { cleanup() } }
                    view.loadUrl(frame)
                }
            }
        }

    private fun empty() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
}
