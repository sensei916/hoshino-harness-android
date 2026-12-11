package app.hoshino.harness.core

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Xml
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
    private const val DOCUMENT = "/preview/document"
    private const val MAX_BYTES = 2 * 1024 * 1024
    internal data class Viewport(val name: String, val width: Int, val height: Int)
    internal val responsiveViewports = listOf(Viewport("phone", 390, 844), Viewport("desktop", 1280, 800))
    internal data class Geometry(val findings: List<String>, val cssWidth: Int? = null, val cssHeight: Int? = null)
    internal data class LocalClick(val target: String, val expected: String) {
        init {
            require(target.matches(Regex("[A-Za-z][A-Za-z0-9_-]{0,63}"))) { "只能使用单个 HTML 元素 ID" }
            require(expected.isNotBlank() && expected.length <= 160) { "请指定可见的验收文本（最多 160 字）" }
        }
        /** No caller-provided program: quote data into the fixed controller and assert a real before/after change. */
        fun script() = "(function(){var e=document.getElementById(" + JSONObject.quote(target) +
            ");if(!e||e.disabled||!e.getClientRects().length||!['BUTTON','INPUT'].includes(e.tagName))return 'missing';" +
            "if(e.tagName==='INPUT'&&!['button','checkbox','radio'].includes(e.type))return 'invalid';" +
            "var expected=" + JSONObject.quote(expected) +
            ";if(!document.body||document.body.innerText.includes(expected))return 'already';" +
            "e.click();return 'clicked';})()"
        fun assertion() = "(function(){return !!document.body&&document.body.innerText.includes(" + JSONObject.quote(expected) + ");})()"
    }
    private data class Frame(val image: Bitmap?, val geometry: Geometry, val errors: Int = 0,
        val blocked: Int = 0, val clickPassed: Boolean? = null)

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
        val hasClick = args.has("verify_click_id") || args.has("verify_text")
        val click = if (hasClick) {
            require(!isSvg) { "互动验收只运行单文件离线 HTML" }
            LocalClick(args.getString("verify_click_id"), args.getString("verify_text"))
        } else null
        val screenshot = args.optBoolean("screenshot", true)
        val vision = screenshot && args.optBoolean("vision", false)
        if (args.optBoolean("responsive", false)) {
            val density = Configuration(context.resources.configuration).apply { densityDpi = 160 }
            val cssContext = context.createConfigurationContext(density)
            val views = JSONObject()
            for ((index, view) in responsiveViewports.withIndex()) {
                views.put(view.name, inspectView(cssContext, snapshot, isSvg, checks, view, screenshot, vision && index == 0, probeWithoutImage = true, click = click))
            }
            return JSONObject().put("views", views)
        }
        val view = Viewport("custom", args.optInt("width", 800).coerceIn(240, 1024), args.optInt("height", 600).coerceIn(240, 1024))
        return inspectView(context, snapshot, isSvg, checks, view, screenshot, vision, probeWithoutImage = false, click = click)
    }

    private suspend fun inspectView(
        context: Context, bytes: ByteArray, isSvg: Boolean, checks: List<String>, view: Viewport,
        screenshot: Boolean, vision: Boolean, probeWithoutImage: Boolean, click: LocalClick?,
    ): JSONObject {
        val findings = checks.toMutableList()
        val result = JSONObject().put("width", view.width).put("height", view.height)
        fun finish() = result.put("findings", JSONArray(findings))
        if ((!screenshot && click == null && (!probeWithoutImage || isSvg)) || "SVG_INVALID" in checks) return finish()
        // Retry a renderer crash once, but don't turn a timeout into a green check.
        val rendered = try {
            render(context, bytes, isSvg, view.width, view.height, screenshot, click)
        } catch (gone: RenderGone) {
            try {
                render(context, bytes, isSvg, view.width, view.height, screenshot, click)?.also { findings.add("RENDER_PROCESS_RECOVERED") }
            } catch (again: RenderGone) {
                findings.add("RENDER_PROCESS_GONE")
                return finish()
            }
        }
        if (rendered == null) {
            findings.add("RENDER_TIMEOUT")
            return finish()
        }
        if (click != null) {
            result.put("localInteraction", rendered.clickPassed == true)
                .put("consoleErrors", rendered.errors).put("blockedRequests", rendered.blocked)
            if (rendered.clickPassed != true) findings.add("HTML_LOCAL_CLICK_ASSERTION")
            if (rendered.errors > 0) findings.add("HTML_CONSOLE_ERRORS")
            if (rendered.blocked > 0) findings.add("HTML_EXTERNAL_REQUEST_BLOCKED")
        }
        val geometry = rendered.geometry
        findings.addAll(geometry.findings)
        geometry.cssWidth?.let { result.put("cssWidth", it) }
        geometry.cssHeight?.let { result.put("cssHeight", it) }
        if (probeWithoutImage && !isSvg && (geometry.cssWidth != view.width || geometry.cssHeight != view.height)) {
            findings.add("HTML_VIEWPORT_MISMATCH")
        }
        val image = rendered.image ?: return finish()
        try {
            if (vision) {
                val key = sha256(bytes)
                if (!visionReviewed.add(key)) findings.add("VISION_REVIEW_USED")
                else withContext(Dispatchers.IO) {
                    val dir = File(context.filesDir, "workspace/web-captures").apply { mkdirs() }
                    val jpg = File(dir, "vision-${UUID.randomUUID()}.jpg")
                    val encoded = visionJpeg(image)
                    if (encoded == null) findings.add("VISION_TOO_LARGE")
                    else { jpg.writeBytes(encoded); result.put("visionImage", "/root/workspace/web-captures/${jpg.name}").put("visionBytes", encoded.size) }
                }
            }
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
            return finish().put("screenshot", path)
        } finally {
            image.recycle()
        }
    }

    internal class RenderGone : IllegalStateException("RENDER_PROCESS_GONE")

    /** One vision review per document content (at most one compressed image is ever offered for the same bytes). */
    private val visionReviewed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    const val VISION_MAX_EDGE = 1024
    const val VISION_MAX_BYTES = 256 * 1024

    private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Target size so the longest edge is at most [VISION_MAX_EDGE], keeping the aspect ratio. */
    internal fun visionSize(width: Int, height: Int): Pair<Int, Int> {
        val edge = maxOf(width, height)
        if (edge <= VISION_MAX_EDGE) return width to height
        val scale = VISION_MAX_EDGE.toDouble() / edge
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    /** JPEG at decreasing quality until it fits [VISION_MAX_BYTES]; null when even the lowest quality does not fit. */
    private fun visionJpeg(image: Bitmap): ByteArray? {
        val (w, h) = visionSize(image.width, image.height)
        val scaled = if (w == image.width && h == image.height) image else Bitmap.createScaledBitmap(image, w, h, true)
        try {
            for (quality in intArrayOf(85, 70, 55, 40, 25)) {
                val out = java.io.ByteArrayOutputStream()
                check(scaled.compress(Bitmap.CompressFormat.JPEG, quality, out))
                if (out.size() <= VISION_MAX_BYTES) return out.toByteArray()
            }
            return null
        } finally {
            if (scaled !== image) scaled.recycle()
        }
    }

    /** Geometry probe run inside the rendered HTML (the page's own scripts stay blocked by the CSP). */
    internal const val HTML_PROBE = "(function(){var c=[],W=innerWidth,d=document.documentElement,b=document.body;" +
        "if(d.scrollWidth>W+1)c.push('HTML_HORIZONTAL_OVERFLOW');var n=0,t=0,im=0,els=b?b.getElementsByTagName('*'):[];" +
        "for(var i=0;i<els.length&&i<4000;i++){var e=els[i],r=e.getBoundingClientRect();if(r.width<=0||r.height<=0)continue;" +
        "if(r.right>W+1||r.left<-1)n++;var s=getComputedStyle(e);" +
        "if((s.overflow==='hidden'||s.overflowX==='hidden'||s.textOverflow==='ellipsis')&&(e.scrollWidth>e.clientWidth+1||e.scrollHeight>e.clientHeight+1)&&e.children.length===0&&e.textContent.trim())t++;" +
        "if(e.tagName==='IMG'&&(!e.complete||e.naturalWidth===0))im++;}" +
        "if(n)c.push('HTML_ELEMENT_OFFSCREEN:'+n);if(t)c.push('HTML_TEXT_CLIPPED:'+t);if(im)c.push('HTML_IMAGE_BROKEN:'+im);" +
        "if(b&&!b.innerText.trim()&&!document.querySelector('svg,img,canvas'))c.push('HTML_BLANK');" +
        "return JSON.stringify({findings:c,cssWidth:innerWidth,cssHeight:innerHeight});})()"

    internal fun parseGeometry(raw: String?): Geometry = runCatching {
        val inner = org.json.JSONTokener(raw ?: "null").nextValue() as? String ?: return Geometry(listOf("HTML_PROBE_FAILED"))
        val data = JSONObject(inner)
        val array = data.getJSONArray("findings")
        val codes = (0 until array.length()).map { array.getString(it) }.filter { Regex("^HTML_[A-Z_]+(:[0-9]+)?$").matches(it) }
        Geometry(codes, data.getInt("cssWidth").takeIf { it > 0 }, data.getInt("cssHeight").takeIf { it > 0 })
    }.getOrElse { Geometry(listOf("HTML_PROBE_FAILED")) }

    private suspend fun render(context: Context, bytes: ByteArray, svg: Boolean, width: Int, height: Int, screenshot: Boolean, click: LocalClick?): Frame? =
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

    /** Untransformed bounding box of rect / line / polyline / polygon / text (text: anchor point only). */
    internal fun shapeBox(name: String, number: (String, Double?) -> Double?, attr: (String) -> String?): List<Double>? = when (name) {
        "rect" -> {
            val x = number("x", 0.0)!!; val y = number("y", 0.0)!!
            val w = number("width", null); val h = number("height", null)
            if (w != null && h != null && w > 0 && h > 0) listOf(x, y, x + w, y + h) else null
        }
        "line" -> {
            val x1 = number("x1", 0.0)!!; val y1 = number("y1", 0.0)!!; val x2 = number("x2", 0.0)!!; val y2 = number("y2", 0.0)!!
            listOf(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
        }
        "polyline", "polygon" -> attr("points")?.trim()?.split(Regex("[,\\s]+"))?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size >= 4 && it.size % 2 == 0 }?.let { p ->
            val xs = p.filterIndexed { i, _ -> i % 2 == 0 }; val ys = p.filterIndexed { i, _ -> i % 2 == 1 }
            listOf(xs.min(), ys.min(), xs.max(), ys.max())
        }
        "text" -> { val x = number("x", 0.0)!!; val y = number("y", 0.0)!!; listOf(x, y, x, y) }
        else -> null
    }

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
                    if (transformDepth == 0 && bounds != null) shapeBox(parser.name, ::number, ::attr)?.let { (x0, y0, x1, y1) ->
                        if (x0 < bounds[0] || y0 < bounds[1] || x1 > bounds[0] + bounds[2] || y1 > bounds[1] + bounds[3])
                            issues.add(when (parser.name) { "text" -> "SVG_TEXT_CLIPPED"; "line", "polyline" -> "SVG_LINE_CLIPPED"; else -> "SVG_SHAPE_CLIPPED" })
                    }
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
