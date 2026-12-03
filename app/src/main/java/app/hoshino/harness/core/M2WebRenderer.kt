package app.hoshino.harness.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object M2WebRenderer {
    suspend fun render(context: Context, args: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val url = args.getString("url")
        val uri = BrowserSession.address(url) ?: error("网页地址格式无效")
        val useLogin = BrowserSession.supportsSeparation() && BrowserSession.shares(context, uri)
        val allowedOrigin = BrowserSession.origin(uri)
        fun isAllowedOrigin(url: String) = BrowserSession.address(url)?.let { BrowserSession.origin(it) } == allowedOrigin
        require(!useLogin || args.optString("script").isBlank()) { "复用登录状态时可提取网页内容，请在浏览器手动操作页面" }
        check(BrowserSession.permitsAgentPage(url)) { "请在浏览器里允许 AI 复用这个站点的登录状态" }
        withTimeout(30_000) {
            suspendCancellableCoroutine { continuation ->
                val view = WebView(context)
                var rendered = false
                var closed = false
                fun cleanup() {
                    if (closed) return
                    closed = true
                    view.stopLoading()
                    view.destroy()
                }
                fun fail(message: String) {
                    cleanup()
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(message))
                }
                if (useLogin) BrowserSession.setLoginProfile(view)
                BrowserSession.configure(view, storage = useLogin)
                view.layout(0, 0, 1080, 1600)
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        val target = request.url.toString()
                        if (useLogin && isAllowedOrigin(target)) return false
                        if (!useLogin && (isAllowedOrigin(target) || BrowserSession.permitsAgentPage(target))) return false
                        fail("网页尝试打开未授权的目标")
                        return true
                    }

                    override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (!useLogin || isAllowedOrigin(request.url.toString())) return null
                        return WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
                    }

                    override fun onPageFinished(v: WebView, address: String) {
                        if (closed || rendered) return
                        if (!isAllowedOrigin(address) && (useLogin || !BrowserSession.permitsAgentPage(address))) {
                            fail("网页跳转到了尚未授权的站点")
                            return
                        }
                        rendered = true
                        val script = args.optString("script").take(20_000).ifBlank { "void(0)" }
                        v.evaluateJavascript(script) {
                            if (closed || !continuation.isActive) { cleanup(); return@evaluateJavascript }
                            v.evaluateJavascript(EXTRACT) { raw ->
                                if (closed || !continuation.isActive) { cleanup(); return@evaluateJavascript }
                                val result = runCatching {
                                    val value = JSONTokener(raw).nextValue() as? String ?: "{}"
                                    JSONObject(value).also { row ->
                                        if (args.optBoolean("screenshot")) row.put("screenshot", capture(context, v))
                                    }
                                }
                                cleanup()
                                result.fold(continuation::resume, continuation::resumeWithException)
                            }
                        }
                    }
                }
                continuation.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { cleanup() } }
                view.loadUrl(url)
            }
        }
    }

    private fun capture(context: Context, view: WebView): String {
        val image = Bitmap.createBitmap(1080, 1600, Bitmap.Config.ARGB_8888)
        val dir = File(context.filesDir, "workspace/web-captures").apply { mkdirs() }
        val file = File(dir, "page-${System.currentTimeMillis()}.png")
        try {
            view.draw(Canvas(image))
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            image.recycle()
        }
        return "/root/workspace/web-captures/${file.name}"
    }

    private const val EXTRACT =
        "JSON.stringify({url:location.href,title:document.title,text:(document.body?.innerText||'').slice(0,300000),html:document.documentElement.outerHTML.slice(0,1000000)})"
}
