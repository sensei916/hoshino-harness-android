package app.hoshino.harness.ui.tools

import android.app.DownloadManager
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.hoshino.harness.core.BrowserSession
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HoshinoTheme
import java.net.URI

private data class BrowserDownload(val uri: URI, val mime: String?, val disposition: String?, val userAgent: String?)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var browser by remember { mutableStateOf<WebView?>(null) }
    var address by remember { mutableStateOf(BrowserSession.last(context)) }
    var current by remember { mutableStateOf<URI?>(null) }
    var shared by remember { mutableStateOf(false) }
    var permission by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<BrowserDownload?>(null) }
    var selected by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val separated = remember { BrowserSession.supportsSeparation() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { document ->
        if (document != null) browser?.settings?.allowContentAccess = true
        selected?.onReceiveValue(document?.let { arrayOf(it) })
        selected = null
    }
    DisposableEffect(Unit) {
        onDispose {
            selected?.onReceiveValue(null)
            selected = null
        }
    }
    PageScaffold("浏览器", onBack, scrollable = false) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            HTextField(address, { address = it }, label = "网页地址", keyboardType = KeyboardType.Uri, mono = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HButton("打开", {
                    val parsed = BrowserSession.address(address)
                    if (parsed == null) toast(context, "请输入有效的 HTTP 或 HTTPS 地址")
                    else browser?.loadUrl(parsed.toASCIIString())
                }, compact = true, enabled = address.isNotBlank())
                HButton("复制正文", {
                    browser?.evaluateJavascript("(document.body?.innerText||'').slice(0,100000)") { raw ->
                        val value = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()
                        if (value.isNullOrBlank()) toast(context, "网页还没有可复制的正文")
                        else { copyToClipboard(context, value); toast(context, "已复制网页正文") }
                    }
                }, compact = true, enabled = current != null)
                HButton(if (shared) "取消共享登录" else "允许 AI 复用登录", {
                    if (shared) {
                        current?.let { BrowserSession.setShared(context, it, false) }
                        shared = false
                    } else permission = true
                }, compact = true, enabled = separated && current?.scheme.equals("https", true))
            }
        }
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    BrowserSession.setLoginProfile(this)
                    BrowserSession.configure(this, storage = true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                            request.url.scheme !in setOf("http", "https")
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.url.scheme !in setOf("file", "content")) return null
                            return WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0)))
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            val uri = BrowserSession.address(url) ?: return
                            address = url
                            current = uri
                            shared = BrowserSession.shares(ctx, uri)
                            BrowserSession.remember(ctx, uri)
                            view.settings.allowContentAccess = false
                            BrowserSession.cookies(view).flush()
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                            selected?.onReceiveValue(null)
                            selected = callback
                            val mime = params.acceptTypes.filter { it.contains('/') }.toTypedArray().ifEmpty { arrayOf("*/*") }
                            runCatching { picker.launch(mime) }.onFailure {
                                selected?.onReceiveValue(null)
                                selected = null
                            }
                            return true
                        }
                    }
                    setDownloadListener { url, ua, disposition, mime, _ ->
                        BrowserSession.address(url)?.takeIf { it.scheme == "https" }?.let { pending = BrowserDownload(it, mime, disposition, ua) }
                    }
                    browser = this
                    BrowserSession.address(address)?.let { loadUrl(it.toASCIIString()) }
                }
            },
            onRelease = { widget -> widget.stopLoading(); widget.destroy(); if (browser === widget) browser = null },
            modifier = Modifier.fillMaxWidth().weight(1f).navigationBarsPadding(),
        )
    }
    val page = current
    if (permission && page != null) HDialog("允许 AI 使用这个站点的登录状态？", { permission = false }, confirmText = "允许本站点", onConfirm = {
        runCatching { BrowserSession.setShared(context, page, true) }.onSuccess { shared = true }
        permission = false
    }) {
        Text("只授权 ${BrowserSession.origin(page)}。后台读取网页时仍遵循当前会话的审批设置。", style = HoshinoTheme.type.caption)
    }
    pending?.let { download ->
        val name = URLUtil.guessFileName(download.uri.toString(), download.disposition, download.mime)
            .replace(Regex("[^\\p{L}\\p{N}()_.-]"), "_").trim('.').take(120).ifBlank { "download" }
        HDialog("下载文件？", { pending = null }, confirmText = "下载", onConfirm = {
            pending = null
            runCatching {
                val request = DownloadManager.Request(Uri.parse(download.uri.toString()))
                    .setTitle(name).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Hoshino/${System.currentTimeMillis()}-$name")
                download.mime?.let(request::setMimeType)
                download.userAgent?.let { request.addRequestHeader("User-Agent", it) }
                context.getSystemService(DownloadManager::class.java).enqueue(request)
            }.onSuccess { toast(context, "已开始下载") }.onFailure { toast(context, "无法开始下载") }
        }) { Text("$name\n${download.uri.host}", style = HoshinoTheme.type.caption) }
    }
}
