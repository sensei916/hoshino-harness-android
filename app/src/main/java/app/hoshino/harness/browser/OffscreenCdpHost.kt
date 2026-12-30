package app.hoshino.harness.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import app.hoshino.harness.core.BrowserSession
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Local CDP operation subset via public WebView APIs. No public debug port and no JavascriptInterface. */
internal class OffscreenCdpHost(private val context: Context) {
    private val tabs = mutableMapOf<Pair<String,String>, Tab>()
    private val main = Handler(Looper.getMainLooper())
    private class Tab(val surface: PreviewSurface, val origin: String) {
        val lock = Mutex()
        val loaded = CompletableDeferred<Unit>()
        val issues = JSONArray()
        val profile = "hoshino-preview-" + UUID.randomUUID()
        var disposed = false
        var assignedProfile = false
        fun issue(category: String, code: Int = 0) {
            if (issues.length() < 80) issues.put(JSONObject().put("category", category).put("code", code))
        }
    }

    suspend fun forget(owners: Set<String>) = withContext(Dispatchers.Main.immediate) {
        tabs.keys.filter { it.first in owners }.forEach { close(it) }
    }

    fun stop() {
        main.post { tabs.keys.toList().forEach { close(it) } }
    }

    private fun close(key: Pair<String,String>) {
        val t = tabs.remove(key) ?: return
        t.disposed = true
        t.loaded.cancel()
        val view = t.surface.web
        runCatching { view.stopLoading() }
        runCatching { (view.parent as? android.view.ViewGroup)?.removeView(view) }
        runCatching { view.destroy() }
        t.surface.destroy()
        if (t.assignedProfile) runCatching { ProfileStore.getInstance().deleteProfile(t.profile) }
    }

    private fun configure(key: Pair<String,String>, t: Tab) {
        val view = t.surface.web
        if (BrowserSession.supportsSeparation()) {
            WebViewCompat.setProfile(view, t.profile)
            t.assignedProfile = true
        } else require(t.origin.isEmpty()) { "预览 HTTP 项目需要支持独立配置的 WebView，亦可预览独立 HTML" }
        BrowserSession.configure(view, storage = false)
        view.settings.apply {
            mediaPlaybackRequiresUserGesture = true
            setGeolocationEnabled(false)
            useWideViewPort = false
            loadWithOverviewMode = false
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            if (t.origin.isEmpty()) blockNetworkLoads = true
        }
        view.setInitialScale(100)
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                    t.issue(if (message.message().startsWith("Uncaught")) "pageError" else "console")
                return true
            }
        }
        view.webViewClient = object : WebViewClient() {
            private fun allowed(request: WebResourceRequest) =
                t.origin.isNotEmpty() && runCatching { origin(request.url.toString()) }.getOrNull() == t.origin

            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !allowed(r)
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (allowed(r)) return null
                main.post { t.issue("network", 403) }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Local only", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, response: WebResourceResponse) {
                t.issue("network", response.statusCode)
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                t.issue("network", e.errorCode)
                if (r.isForMainFrame) t.loaded.completeExceptionally(IllegalStateException("页面载入失败"))
            }
            override fun onPageFinished(v: WebView, url: String) { t.loaded.complete(Unit) }
            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (tabs[key] === t) close(key)
                return true
            }
        }
    }

    suspend fun run(a: JSONObject): JSONObject = withContext(Dispatchers.Main.immediate) {
        val key = a.getString("sessionId") to a.getString("tab")
        require(key.first.isNotBlank() && key.first.length <= 512 && key.second.matches(Regex("[a-zA-Z0-9_-]{1,45}")))
        val action = a.getString("action")
        if (action == "close") {
            close(key)
            return@withContext JSONObject().put("closed", true)
        }
        require(action == "open" || action == "step")
        val w = a.getInt("width")
        val h = a.getInt("height")
        require(w in 240..1920 && h in 240..1920 && w*h <= 2_073_600)
        if (action == "open") {
            close(key)
            require(tabs.size < 6) { "请先释放一个预览标签" }
            val address = a.optString("url")
            val html = a.optString("html")
            require(address.isBlank() xor html.isBlank())
            require(html.toByteArray().size <= 2 * 1024 * 1024)
            val base = if (address.isNotBlank()) origin(address) else ""
            val t = Tab(PreviewSurface(context, w, h), base)
            tabs[key] = t
            try {
                configure(key, t)
                if (base.isBlank()) t.surface.web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                else t.surface.web.loadUrl(address)
            } catch (e: Throwable) {
                close(key)
                throw e
            }
        }
        val t = tabs[key] ?: error("标签页已关闭")
        try {
            withTimeout(30_000) {
                t.lock.withLock {
                    t.loaded.await()
                    t.surface.resize(w, h)
                    val actions = a.optJSONArray("actions") ?: JSONArray()
                    require(actions.length() <= 48)
                    for (i in 0 until actions.length()) {
                        check(!t.disposed)
                        WebTouch.run(t.surface.web, actions.getJSONObject(i))
                    }
                    val craft = a.optJSONObject("craft")
                    val clock = craft?.let {
                        JSONObject(WebTouch.eval(t.surface.web, CraftWebProbe.seek(it)))
                    }
                    val picture = a.optBoolean("picture")
                    if (a.optBoolean("settle", true) || picture) t.surface.frame()
                    check(!t.disposed)
                    val tree = JSONObject(WebTouch.eval(t.surface.web, WEB_DOM_PROBE))
                    if (craft != null) {
                        val scene = JSONObject(WebTouch.eval(t.surface.web, CraftWebProbe.inspect(craft)))
                        tree.put("scene", scene.put("clock", clock))
                    }
                    tree.put("issues", t.issues).put("engine", "Android WebView · DOM + MotionEvent")
                    if (picture) tree.put("image", t.surface.jpeg())
                    tree
                }
            }
        } catch (e: Exception) {
            if (tabs[key] === t) close(key)
            throw e
        }
    }

    companion object {
        internal fun origin(address: String): String {
            val uri = URI(address)
            require(uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost", "[::1]"))
            require(uri.userInfo == null && uri.port in 1..65535)
            return BrowserSession.origin(uri)
        }
    }
}
