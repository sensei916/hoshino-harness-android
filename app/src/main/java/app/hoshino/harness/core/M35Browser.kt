package app.hoshino.harness.core

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlin.coroutines.resume

/** Short-lived browser sessions owned exclusively by their originating conversation. */
internal class M35Browser(private val context: Context) {
    private val pages = mutableMapOf<String, Page>()
    private val handler = Handler(Looper.getMainLooper())

    private class Page(val view: WebView, val origin: String) {
        val mutex = Mutex()
        var document = UUID.randomUUID().toString()
        var revision = 0
        var previous = emptyMap<String, String>()
        var ready = CompletableDeferred<Boolean>()
        var waiting: Pair<String, CompletableDeferred<Unit>>? = null
        val actions = linkedMapOf<String, JSONObject>()
        var expiry: Runnable? = null
        var closed = false
    }

    suspend fun run(args: JSONObject): JSONObject = withContext(Dispatchers.Main) {
        val owner = args.getString("sessionId").takeIf { it.isNotBlank() } ?: error("缺少对话")
        val operation = args.getString("operation")
        if (operation == "open") {
            close(owner)
            open(owner, args.getString("url"))
        }
        val page = pages[owner] ?: error("浏览器会话已关闭，请打开页面")
        try {
            page.mutex.withLock {
                when (operation) {
                    "close" -> { close(owner); JSONObject().put("closed", true) }
                    "open", "snapshot" -> snapshot(page)
                    "click" -> click(page, args)
                    "wait" -> waitForText(page, args)
                    else -> error("未知浏览器操作")
                }
            }
        } catch (failure: Exception) {
            if (operation == "open" && pages[owner] === page) close(owner)
            throw failure
        } finally {
            if (pages[owner] === page) expire(owner, page)
        }
    }

    suspend fun forget(owners: Set<String>) = withContext(Dispatchers.Main) {
        owners.forEach(::close)
    }

    private fun open(owner: String, url: String) {
        val uri = BrowserSession.address(url) ?: error("网页地址无效")
        require(BrowserSession.supportsSeparation()) { "需要支持独立会话的 Android WebView" }
        require(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { "当前 WebView 不支持页面事件" }
        require(pages.size < 2) { "已有两个进行中的浏览器会话" }
        val view = WebView(context)
        val page = Page(view, BrowserSession.origin(uri))
        WebViewCompat.setProfile(view, "hoshino-agent-pages")
        BrowserSession.configure(view, storage = false)
        view.layout(0, 0, 1080, 1600)
        fun sameOrigin(address: String) = BrowserSession.address(address)?.let(BrowserSession::origin) == page.origin
        WebViewCompat.addWebMessageListener(view, "hoshinoWait", setOf(page.origin)) { _, message, _, main, _ ->
            val pending = page.waiting
            if (main && pending?.first == message.data) pending?.second?.complete(Unit)
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !sameOrigin(request.url.toString())

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (sameOrigin(request.url.toString())) null
                else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!sameOrigin(url)) { close(owner); return }
                if (page.ready.isCompleted) page.ready = CompletableDeferred()
                page.document = UUID.randomUUID().toString()
                page.revision = 0
                page.previous = emptyMap()
                page.waiting?.second?.complete(Unit)
            }

            override fun onPageFinished(view: WebView, url: String) {
                page.ready.complete(sameOrigin(url))
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                close(owner)
                return true
            }
        }
        pages[owner] = page
        expire(owner, page)
        view.loadUrl(uri.toASCIIString())
    }

    private fun expire(owner: String, page: Page) {
        page.expiry?.let(handler::removeCallbacks)
        page.expiry = Runnable { if (pages[owner] === page) close(owner) }.also {
            handler.postDelayed(it, 5 * 60_000L)
        }
    }

    private fun close(owner: String) {
        val page = pages.remove(owner) ?: return
        page.closed = true
        page.expiry?.let(handler::removeCallbacks)
        page.ready.complete(false)
        page.waiting?.second?.complete(Unit)
        page.view.stopLoading()
        page.view.destroy()
    }

    private suspend fun ready(page: Page) {
        check(withTimeout(15_000) { page.ready.await() } && !page.closed) { "网页未就绪" }
    }

    private suspend fun eval(page: Page, script: String): String? = withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine { continuation ->
            if (page.closed) continuation.resume(null)
            else page.view.evaluateJavascript(script) { value ->
                if (continuation.isActive) continuation.resume(runCatching { JSONTokener(value).nextValue() }.getOrNull() as? String)
            }
        }
    }

    private suspend fun snapshot(page: Page): JSONObject {
        ready(page)
        val document = page.document
        val revision = ++page.revision
        val prefix = "$document.$revision."
        val raw = eval(page, SNAPSHOT.replace("__PREFIX__", JSONObject.quote(prefix))) ?: error("无法读取网页快照")
        check(!page.closed && document == page.document) { "网页已经跳转，请重新读取快照" }
        val result = JSONObject(raw)
        val rows = result.getJSONArray("elements")
        val current = (0 until rows.length()).associate { index ->
            val row = rows.getJSONObject(index)
            index.toString() to "${row.optString("role")} ${row.optString("label")}"
        }
        val added = current.filter { (key, value) -> page.previous[key] != value }.values
        val removed = page.previous.filter { (key, value) -> current[key] != value }.values
        page.previous = current
        return result.put("document", document).put("revision", revision)
            .put("added", JSONArray(added)).put("removed", JSONArray(removed))
    }

    private suspend fun click(page: Page, args: JSONObject): JSONObject {
        val key = args.optString("operation_id", args.optString("ref"))
        require(key.length in 8..160) { "操作 ID 无效" }
        page.actions[key]?.let { return JSONObject(it.toString()).put("duplicate", true) }
        val ref = args.getString("ref")
        if (!ref.startsWith("${page.document}.${page.revision}.") || !ref.matches(Regex("[a-z0-9.\\-]{1,96}"))) {
            return JSONObject().put("state", "not-sent").put("reason", "STALE_BROWSER_REF")
        }
        if (page.actions.size >= 128) return JSONObject().put("state", "not-sent").put("reason", "ACTION_LIMIT")
        val result = JSONObject().put("state", "unknown")
        page.actions[key] = result
        val response = eval(page, CLICK.replace("__REF__", JSONObject.quote(ref)))
        if (response == "sent" || response == "not-sent") result.put("state", response)
        return result
    }

    private suspend fun waitForText(page: Page, args: JSONObject): JSONObject {
        ready(page)
        val document = page.document
        val text = args.getString("text").take(200).takeIf { it.isNotBlank() } ?: error("等待文本为空")
        val id = UUID.randomUUID().toString()
        val event = CompletableDeferred<Unit>()
        page.waiting = id to event
        val timeout = args.optLong("timeout_ms", 7_000).coerceIn(200, 20_000)
        val predicate = "(document.body?.innerText || '').includes(${JSONObject.quote(text)})"
        try {
            val early = eval(page, """
                (() => {
                  if ($predicate) return "found";
                  const observer = new MutationObserver(() => {
                    if ($predicate) { observer.disconnect(); hoshinoWait.postMessage(${JSONObject.quote(id)}); }
                  });
                  observer.observe(document.documentElement, {subtree:true,childList:true,characterData:true,attributes:true});
                  setTimeout(() => observer.disconnect(), $timeout);
                  return "watching";
                })()
            """.trimIndent())
            if (early != "found" && early != "watching") return JSONObject().put("matched", false).put("reason", "PAGE_UNAVAILABLE")
            if (early == "watching") withTimeoutOrNull(timeout) { event.await() }
            if (document != page.document || page.closed) return JSONObject().put("matched", false).put("reason", "DOCUMENT_CHANGED")
            return JSONObject().put("matched", eval(page, "String($predicate)") == "true")
        } finally { page.waiting = null }
    }

    companion object {
        private val SNAPSHOT = """
            (() => {
              const elements = [];
              const refs = new Map();
              const candidates = document.querySelectorAll('a[href],button,input,select,textarea,[role="button"],[role="link"]');
              for (const element of candidates) {
                if (elements.length >= 60) break;
                const box = element.getBoundingClientRect();
                if (!box.width || !box.height || element.closest('[hidden],[inert]')) continue;
                const ref = __PREFIX__ + elements.length;
                const label = (element.getAttribute('aria-label') || element.innerText || element.getAttribute('title') ||
                   element.getAttribute('placeholder') || '').trim().replace(/\s+/g, ' ').slice(0,120);
                refs.set(ref, element);
                elements.push({ref,role:element.getAttribute('role') || element.tagName.toLowerCase(),label});
              }
              window.__hoshinoRefs = refs;
              return JSON.stringify({url:location.href,title:document.title.slice(0,160),
                  text:(document.body?.innerText || '').slice(0,6000),elements});
            })()
        """.trimIndent()
        private val CLICK = """
            (() => {
              const element = window.__hoshinoRefs?.get(__REF__);
              if (!element?.isConnected || element.disabled || element.closest('[hidden],[inert],[aria-disabled="true"]')) return 'not-sent';
              const box = element.getBoundingClientRect();
              if (!box.width || !box.height) return 'not-sent';
              element.click();
              return 'sent';
            })()
        """.trimIndent()
    }
}
