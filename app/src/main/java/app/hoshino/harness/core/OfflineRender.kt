package app.hoshino.harness.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Xml
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.StringReader
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object OfflineRender {
    private const val ORIGIN = "https://appassets.androidplatform.net"
    private const val DOCUMENT = "/preview/document"
    private const val MAX_BYTES = 2 * 1024 * 1024

    suspend fun inspect(context: Context, file: File, args: JSONObject): JSONObject {
        val snapshot = withContext(Dispatchers.IO) {
            require(file.extension.lowercase() in setOf("html", "htm", "svg")) { "请选择工作区 HTML 或 SVG 文件" }
            file.inputStream().use { input ->
                val bytes = ByteArray(MAX_BYTES + 1)
                var size = 0
                while (size < bytes.size) {
                    val count = input.read(bytes, size, bytes.size - size)
                    if (count < 0) break
                    size += count
                }
                require(size <= MAX_BYTES) { "预览文件超过 2 MiB" }
                bytes.copyOf(size)
            }
        }
        val isSvg = file.extension.equals("svg", ignoreCase = true)
        val checks = if (isSvg) inspectSvg(snapshot.toString(Charsets.UTF_8)) else emptyList()
        val width = args.optInt("width", 800).coerceIn(240, 1024)
        val height = args.optInt("height", 600).coerceIn(240, 1024)
        val result = JSONObject().put("width", width).put("height", height).put("findings", JSONArray(checks))
        if (!args.optBoolean("screenshot", true) || "SVG_INVALID" in checks) return result
        val image = render(context, snapshot, isSvg, width, height)
        try {
            val path = withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "workspace/web-captures").apply { mkdirs() }
                val png = File(dir, "inspection-${UUID.randomUUID()}.png")
                try {
                    png.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    "/root/workspace/web-captures/${png.name}"
                } catch (failure: Exception) {
                    png.delete()
                    throw failure
                }
            }
            return result.put("screenshot", path)
        } finally {
            image.recycle()
        }
    }

    private suspend fun render(context: Context, bytes: ByteArray, svg: Boolean, width: Int, height: Int): Bitmap =
        withContext(Dispatchers.Main) {
            withTimeout(12_000) {
                suspendCancellableCoroutine { continuation ->
                    val view = WebView(context)
                    val frame = "$ORIGIN$DOCUMENT"
                    val loader = WebViewAssetLoader.Builder().addPathHandler("/preview/") { path ->
                        if (path != "document") null else WebResourceResponse(
                            if (svg) "image/svg+xml" else "text/html", "UTF-8", 200, "OK",
                            mapOf(
                                "Content-Security-Policy" to "default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:; form-action 'none'; base-uri 'none'",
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
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        domStorageEnabled = false
                        blockNetworkLoads = true
                    }
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                            if (request.url.toString() == frame) loader.shouldInterceptRequest(Uri.parse(frame)) ?: empty()
                            else empty()

                        override fun onPageFinished(view: WebView, url: String) {
                            if (closed || url != frame) return
                            view.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (closed || !continuation.isActive) return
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
                                    continuation.resume(image) { _, bitmap, _ -> bitmap.recycle() }
                                }
                            })
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            cleanup()
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException("RENDER_PROCESS_GONE"))
                            return true
                        }
                    }
                    continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { cleanup() } }
                    view.loadUrl(frame)
                }
            }
        }

    private fun empty() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Checks circles and ellipses in the root coordinate system. Transformed geometry is left to visual inspection. */
    internal fun inspectSvg(source: String): List<String> {
        if (Regex("<!(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(source)) return listOf("SVG_INVALID")
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(StringReader(source))
            var bounds: List<Double>? = null
            var transformDepth = 0
            var root = false
            val issues = linkedSetOf<String>()
            fun attr(name: String) = parser.getAttributeValue(null, name)
            fun number(name: String, fallback: Double? = null) = attr(name)?.toDoubleOrNull()?.takeIf(Double::isFinite) ?: fallback
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.END_TAG && parser.depth == transformDepth) transformDepth = 0
                if (parser.eventType == XmlPullParser.START_TAG) {
                    if (parser.depth == 1) {
                        require(parser.name == "svg")
                        root = true
                        bounds = attr("viewBox")?.trim()?.split(Regex("[,\\s]+"))?.map(String::toDouble)
                        if (bounds == null) issues.add("SVG_VIEWBOX_MISSING")
                        else require(bounds.size == 4 && bounds.all(Double::isFinite) && bounds[2] > 0 && bounds[3] > 0)
                    }
                    if (transformDepth == 0 && (attr("transform") != null || parser.depth > 1 && parser.name in setOf("svg","defs","clipPath","marker","symbol"))) transformDepth = parser.depth
                    if (transformDepth == 0 && bounds != null && parser.name in setOf("circle", "ellipse")) {
                        val x = number("cx", 0.0)!!
                        val y = number("cy", 0.0)!!
                        val rx = number(if (parser.name == "circle") "r" else "rx")
                        val ry = number(if (parser.name == "circle") "r" else "ry")
                        if (rx != null && ry != null && rx > 0 && ry > 0 &&
                            (x - rx < bounds[0] || y - ry < bounds[1] || x + rx > bounds[0] + bounds[2] || y + ry > bounds[1] + bounds[3])) {
                            val wheel = listOf(attr("id"), attr("class")).any { it?.contains("wheel", true) == true }
                            issues.add(if (wheel) "SVG_WHEEL_CLIPPED" else "SVG_SHAPE_CLIPPED")
                        }
                    }
                }
                parser.next()
            }
            require(root)
            issues.toList()
        }.getOrElse { listOf("SVG_INVALID") }
    }
}
