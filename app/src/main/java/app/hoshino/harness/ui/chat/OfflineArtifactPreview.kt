package app.hoshino.harness.ui.chat

import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** User-initiated playback. The separate static inspect path does not execute delivery scripts. */
@Composable
internal fun OfflineArtifactPreview(file: File?, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var attempt by remember(file?.path) { mutableIntStateOf(0) }
        var rendererGone by remember(file?.path, attempt) { mutableStateOf(false) }
        val document by produceState<Result<String>?>(null, file?.path, attempt) {
            value = withContext(Dispatchers.IO) {
                val source = file ?: return@withContext Result.failure(IllegalArgumentException("文件已移走"))
                try {
                    Result.success(OfflinePreviewDocument.read(source))
                } catch (failure: java.io.IOException) {
                    Result.failure(failure)
                } catch (failure: SecurityException) {
                    Result.failure(failure)
                }
            }
        }
        Column(Modifier.fillMaxSize().then(if (HoshinoTheme.ambientGlass) Modifier.hoshinoBackdrop() else Modifier.background(HoshinoTheme.colors.surface)).systemBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("离线预览", color = HoshinoTheme.colors.text)
                HButton("关闭", onDismiss, compact = true)
            }
            val result = document
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    rendererGone -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("预览意外中断，原文件未改动。", color = HoshinoTheme.colors.text)
                        HButton("重新打开", { attempt++ }, compact = true)
                    }
                    result == null -> Text("正在打开…", color = HoshinoTheme.colors.text)
                    result.isFailure -> Text(
                        when (result.exceptionOrNull()) {
                            is java.io.FileNotFoundException, is SecurityException -> "无法读取文件，可能已经移走"
                            else -> result.exceptionOrNull()?.message ?: "无法打开文件"
                        },
                        color = HoshinoTheme.colors.text,
                        modifier = Modifier.padding(16.dp),
                    )
                    else -> key(file?.path, attempt) {
                        val html = result.getOrThrow()
                        AndroidView(
                            factory = { context ->
                                WebView(context).apply {
                                    settings.javaScriptEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.domStorageEnabled = false
                                    settings.blockNetworkLoads = true
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    settings.setSupportMultipleWindows(false)
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                            rendererGone = true
                                            return true
                                        }
                                    }
                                    loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                            onRelease = { it.destroy() },
                        )
                    }
                }
            }
        }
    }
}
