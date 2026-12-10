package app.hoshino.harness.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 一轮回答下面的交付文件卡（预览 / 保存 / 分享·打开）。 */
@Composable
fun DeliveredFiles(files: List<DeliveredFile>) {
    val client = Hoshino.client as? DshHarnessClient
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    files.forEach { row ->
        key(row.id) {
            var preview by remember(row.id) { mutableStateOf(false) }
            var fullscreen by remember(row.id) { mutableStateOf(false) }
            var offlinePreview by remember(row.id) { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).hairlineCard(HoshinoTheme.colors.surface, HoshinoTheme.colors.line).padding(12.dp)) {
                Text(row.name, style = HoshinoTheme.type.bodyMedium, color = HoshinoTheme.colors.text)
                Text("${row.bytes / 1024} KB · ${row.name.substringAfterLast('.', "文件").uppercase()}", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3)
                if (client != null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HButton("预览", { preview = true }, compact = true)
                    if (FullscreenPreview.supports(row.name)) HButton("全屏", { fullscreen = true }, compact = true)
                    HButton("保存", { scope.launch { runCatching { client.m2.save(client.m2.workspaceFile(row.path), row.name) }.onSuccess { toast(context, "已保存到下载/Hoshino") }.onFailure { toast(context, it.message ?: "保存失败") } } }, compact = true)
                    HButton("分享/打开", { runCatching { AppMedia(context).shareFile(client.m2.workspaceFile(row.path)) }.onFailure { toast(context, it.message ?: "文件失效") } }, compact = true)
                }
            }
            if (preview && client != null) HSheet(onDismiss = { preview = false }, title = row.name) {
                if (FullscreenPreview.supports(row.name)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (OfflinePreviewDocument.supports(row.name)) {
                        HButton("离线播放", { preview = false; offlinePreview = true }, compact = true)
                    }
                    HButton("全屏查看", { preview = false; fullscreen = true }, compact = true)
                }
                FilePreview(client, row)
            }
            if (fullscreen && client != null) FullscreenFilePreview(client, row) { fullscreen = false }
            if (offlinePreview && client != null) {
                val file = remember(row.path) { runCatching { client.m2.workspaceFile(row.path) }.getOrNull() }
                OfflineArtifactPreview(file) { offlinePreview = false }
            }
        }
    }
}

/** 预览内容。所有文件读取与解码都在 Dispatchers.IO，图片/PDF 按显示尺寸下采样。 */
@Composable
private fun FilePreview(client: DshHarnessClient, row: DeliveredFile) {
    val context = LocalContext.current
    val file = remember(row.path) { runCatching { client.m2.workspaceFile(row.path) }.getOrNull() }
    if (file == null) { Text("文件已移走"); return }
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val targetWidth = with(density) { config.screenWidthDp.dp.roundToPx() }.coerceIn(320, 2048)
    val targetHeight = with(density) { 550.dp.roundToPx() }
    when (file.extension.lowercase()) {
        "png", "jpg", "jpeg", "webp", "gif" -> {
            val bitmap by produceState<ImageBitmap?>(null, file.path, targetWidth) { value = withContext(Dispatchers.IO) { PreviewDecoder.decodeSampled(file, targetWidth, targetHeight * 2)?.asImageBitmap() } }
            bitmap?.let { androidx.compose.foundation.Image(it, row.name, Modifier.fillMaxWidth().heightIn(max = 500.dp)) } ?: ShimmerText("正在解码…", HoshinoTheme.type.caption)
        }
        "pdf" -> {
            val bitmap by produceState<ImageBitmap?>(null, file.path, targetWidth) { value = withContext(Dispatchers.IO) { PreviewDecoder.renderPdfFirstPage(file, targetWidth)?.asImageBitmap() } }
            bitmap?.let { androidx.compose.foundation.Image(it, row.name, Modifier.fillMaxWidth().heightIn(max = 550.dp)) } ?: ShimmerText("正在渲染…", HoshinoTheme.type.caption)
        }
        "mp4", "webm" -> AndroidView(factory = { android.widget.VideoView(it).apply { setVideoURI(AppMedia(context).uri(file)); setMediaController(android.widget.MediaController(it).also { c -> c.setAnchorView(this) }); start() } }, modifier = Modifier.fillMaxWidth().height(300.dp))
        "mp3", "wav", "m4a", "flac" -> {
            var player by remember(file.path) { mutableStateOf<android.media.MediaPlayer?>(null) }
            var sessionId by remember(file.path) { mutableStateOf<Int?>(null) }
            val tuning = remember(context) { app.hoshino.harness.audio.TuningMaster.of(context) }
            DisposableEffect(file.path) { onDispose {
                sessionId?.let(tuning::unregisterOwned)
                player?.let { runCatching { it.release() } }
            } }
            HButton("播放 / 暂停", {
                runCatching {
                    if (player == null) player = android.media.MediaPlayer.create(context, AppMedia(context).uri(file))?.also { media ->
                        val ownedId = media.audioSessionId
                        sessionId = ownedId
                        media.setOnCompletionListener { tuning.unregisterOwned(ownedId) }
                        runCatching {
                            media.addOnRoutingChangedListener({ route ->
                                runCatching { tuning.ownedRouteChanged(ownedId, route.routedDevice?.type) }
                            }, android.os.Handler(android.os.Looper.getMainLooper()))
                        }
                    }
                    player?.let { media ->
                        val ownedId = sessionId
                        if (media.isPlaying) {
                            media.pause()
                            ownedId?.let(tuning::unregisterOwned)
                        } else {
                            ownedId?.let { runCatching { tuning.registerOwned(it) } }
                            media.start()
                            ownedId?.let { runCatching { tuning.ownedRouteChanged(it, media.routedDevice?.type) } }
                        }
                    }
                }.onFailure {
                    sessionId?.let(tuning::unregisterOwned)
                    player?.let { runCatching { it.release() } }
                    player = null
                    sessionId = null
                }
            })
        }
        else -> {
            val text by produceState<String?>(null, file.path) { value = withContext(Dispatchers.IO) { PreviewDecoder.text(file) } }
            val mono = file.extension.lowercase() != "docx"
            text?.let { SelectionContainer { Text(it, style = if (mono) HoshinoTheme.type.code else HoshinoTheme.type.body, color = HoshinoTheme.colors.text, modifier = Modifier.heightIn(max = 550.dp).verticalScroll(rememberScrollState())) } }
                ?: ShimmerText("正在读取…", HoshinoTheme.type.caption)
        }
    }
}

internal object PreviewDecoder {
    /** 2 的幂下采样，使解码后宽高不超过请求尺寸（不会把 4000px 的图整张解进内存）。 */
    fun sampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        if (width <= 0 || height <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= reqWidth || height / (sample * 2) >= reqHeight) sample *= 2
        return sample
    }

    fun decodeSampled(file: File, reqWidth: Int, reqHeight: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight) }
        BitmapFactory.decodeFile(file.path, options)
    }.getOrNull()

    fun renderPdfFirstPage(file: File, targetWidth: Int): Bitmap? = runCatching {
        android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            android.graphics.pdf.PdfRenderer(fd).use { pdf ->
                pdf.openPage(0).use { page ->
                    val scale = targetWidth.toFloat() / page.width.coerceAtLeast(1)
                    val w = targetWidth
                    val h = (page.height * scale).toInt().coerceIn(1, targetWidth * 3)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(android.graphics.Color.WHITE)
                        val matrix = android.graphics.Matrix().apply { setScale(scale, scale) }
                        page.render(it, null, matrix, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    }.getOrNull()

    fun text(file: File): String = when (file.extension.lowercase()) {
        "zip" -> runCatching { java.util.zip.ZipFile(file).use { it.entries().asSequence().take(2000).joinToString("\n") { e -> "${e.name} · ${e.size} B" } } }.getOrDefault("压缩包无法读取")
        "docx" -> runCatching { java.util.zip.ZipFile(file).use { zip -> val e = zip.getEntry("word/document.xml") ?: error("没有正文"); require(e.size in 0..5L * 1024 * 1024); zip.getInputStream(e).bufferedReader().use { it.readText().replace(Regex("</w:p>"), "\n").replace(Regex("<[^>]*>"), "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">") } } }.getOrDefault("无法读取 DOCX 正文，请用其他应用打开")
        else -> if (file.length() > 2 * 1024 * 1024) "文件较大，请使用其他应用打开" else runCatching { file.readText() }.getOrDefault("二进制文件，请使用其他应用打开")
    }
}

/** 全屏查看：图片 / PDF 首页可双指缩放、拖动，双击复位；文本铺满整屏可滚动。点「关闭」或返回键退出。 */
internal object FullscreenPreview {
    private val visual = setOf("png", "jpg", "jpeg", "webp", "gif", "pdf")
    private val textual = setOf("txt", "md", "json", "csv", "log", "html", "htm", "svg", "xml", "kt", "ts", "js", "py", "java", "c", "cpp", "rs", "go", "sh", "yaml", "yml", "docx")
    fun supports(name: String): Boolean = name.substringAfterLast('.', "").lowercase().let { it in visual || it in textual }
    fun isVisual(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in visual
    /** 缩放夹在 1..8 倍；回到 1 倍时平移归零，避免图片被拖出屏幕找不回来。 */
    fun clampScale(scale: Float): Float = scale.coerceIn(1f, 8f)
    fun clampOffset(offset: Float, scale: Float, extent: Float): Float {
        if (scale <= 1f || extent <= 0f) return 0f
        val limit = extent * (scale - 1f) / 2f
        return offset.coerceIn(-limit, limit)
    }
}

@Composable
private fun FullscreenFilePreview(client: DshHarnessClient, row: DeliveredFile, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val file = remember(row.path) { runCatching { client.m2.workspaceFile(row.path) }.getOrNull() }
        val density = LocalDensity.current
        val config = LocalConfiguration.current
        val widthPx = with(density) { config.screenWidthDp.dp.roundToPx() }.coerceIn(320, 4096)
        val heightPx = with(density) { config.screenHeightDp.dp.roundToPx() }.coerceIn(320, 4096)
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
            when {
                file == null -> Text("文件已移走", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.align(androidx.compose.ui.Alignment.Center))
                FullscreenPreview.isVisual(row.name) -> {
                    val bitmap by produceState<ImageBitmap?>(null, file.path, widthPx) {
                        value = withContext(Dispatchers.IO) { (if (file.extension.equals("pdf", true)) PreviewDecoder.renderPdfFirstPage(file, widthPx * 2) else PreviewDecoder.decodeSampled(file, widthPx * 2, heightPx * 2))?.asImageBitmap() }
                    }
                    var scale by remember { mutableStateOf(1f) }
                    var dx by remember { mutableStateOf(0f) }
                    var dy by remember { mutableStateOf(0f) }
                    val state = androidx.compose.foundation.gestures.rememberTransformableState { zoom, pan, _ ->
                        scale = FullscreenPreview.clampScale(scale * zoom)
                        dx = FullscreenPreview.clampOffset(dx + pan.x, scale, widthPx.toFloat())
                        dy = FullscreenPreview.clampOffset(dy + pan.y, scale, heightPx.toFloat())
                    }
                    bitmap?.let {
                        androidx.compose.foundation.Image(it, row.name, Modifier.fillMaxSize()
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = 1f; dx = 0f; dy = 0f }) }
                            .transformable(state)
                            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = dx; translationY = dy },
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    } ?: Text("正在加载…", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.align(androidx.compose.ui.Alignment.Center))
                }
                else -> {
                    val text by produceState<String?>(null, file.path) { value = withContext(Dispatchers.IO) { PreviewDecoder.text(file) } }
                    Box(Modifier.fillMaxSize().then(if (HoshinoTheme.ambientGlass) Modifier.hoshinoBackdrop() else Modifier.background(HoshinoTheme.colors.surface)).statusBarsPadding().padding(top = 48.dp)) {
                        text?.let { SelectionContainer { Text(it, style = HoshinoTheme.type.code, color = HoshinoTheme.colors.text, modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) } }
                            ?: ShimmerText("正在读取…", HoshinoTheme.type.caption)
                    }
                }
            }
            Row(Modifier.align(androidx.compose.ui.Alignment.TopEnd).statusBarsPadding().padding(8.dp)) { HButton("关闭", onDismiss, compact = true) }
        }
    }
}
