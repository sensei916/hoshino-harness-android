package app.hoshino.harness.ui.extensions

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.McpPreview
import app.hoshino.harness.core.McpPreviewSource
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.min

private data class ViewSource(
    val title: String, val server: String = "", val uri: String = "", val tool: String = "",
    val interactive: Boolean = false,
    val canTrigger: Boolean = false,
)
private data class ManualView(val source: ViewSource, val token: String)
private data class Frame(val text: String = "", val image: Bitmap? = null)

@Composable
internal fun McpViewportScreen(onBack: () -> Unit) {
    val client = Hoshino.client as? DshHarnessClient
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = state.isAtLeast(Lifecycle.State.RESUMED)
    val colors = HoshinoTheme.colors
    val scope = rememberCoroutineScope()
    val contextForToast = androidx.compose.ui.platform.LocalContext.current
    val pinned by McpPreview.pinned.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var sources by remember { mutableStateOf<List<ViewSource>>(emptyList()) }
    var current by remember { mutableStateOf<ViewSource?>(null) }
    var error by remember { mutableStateOf("") }
    var interval by remember { mutableLongStateOf(2000) }
    var live by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<Frame?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var manual by remember { mutableStateOf<ManualView?>(null) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var bindings by remember { mutableStateOf<List<JSONObject>?>(null) }

    suspend fun request(op: String, args: JSONObject = JSONObject()): JSONObject =
        (client ?: error("内核未连接")).m2Control("mcp", args.put("op", op))

    fun send(event: String, data: JSONObject = JSONObject()) {
        val control = manual ?: return
        if (!visible || busy) return
        busy = true
        scope.launch {
            try {
                request("viewport-input", data.put("server", control.source.server).put("uri", control.source.uri)
                    .put("token", control.token).put("event", event))
                if (event == "text") input = ""
                refresh++
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "操作没有得到确认。请先查看最新画面再重试。" }
            finally { busy = false }
        }
    }

    LaunchedEffect(manual, visible) {
        val control = manual ?: return@LaunchedEffect
        if (!visible) { manual = null; input = ""; return@LaunchedEffect }
        try { kotlinx.coroutines.awaitCancellation() }
        finally {
            withContext(NonCancellable) {
                runCatching { request("viewport-release", JSONObject().put("server", control.source.server).put("token", control.token)) }
            }
        }
    }

    LaunchedEffect(refresh, visible) {
        if (!visible || current != null) return@LaunchedEffect
        try {
            val data = request("viewport-list")
            val resources = data.optJSONArray("resources")
            val outputs = data.optJSONArray("outputs")
            sources = buildList {
                for (i in 0 until (resources?.length() ?: 0)) {
                    val row = resources?.optJSONObject(i) ?: continue
                    val mime = row.optString("mime")
                    if (mime.isNotBlank() && mime !in supportedMime) continue
                    val uri = row.optString("uri")
                    if (uri.isNotBlank()) add(ViewSource(row.optString("name").ifBlank { "服务器预览" }, row.optString("server"), uri,
                        interactive = row.optBoolean("interactive"), canTrigger = row.optBoolean("canTrigger")))
                }
                for (i in 0 until (outputs?.length() ?: 0)) {
                    val row = outputs?.optJSONObject(i) ?: continue
                    val tool = row.optString("id")
                    if (tool.isNotBlank()) add(ViewSource(tool.removePrefix("mcp__").replace("__", " · ").replace('_', ' '), tool = tool))
                }
            }
            error = ""
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "无法读取 MCP 画面。请检查服务器连接后刷新。" }
    }
    LaunchedEffect(current, refresh, live, interval, visible, manual) {
        val source = current ?: return@LaunchedEffect
        if (!visible) return@LaunchedEffect
        var last: String? = null
        var revision: Long? = null
        val watch = (live || manual != null) && source.uri.isNotBlank()
        try {
        do {
            try {
                val data = request("viewport-frame",
                    JSONObject().put("server", source.server).put("uri", source.uri).put("tool", source.tool)
                        .put("token", manual?.token).put("watch", watch).put("since", revision))
                val content = data.optJSONObject("frame")
                revision = data.optLong("revision", -1L).takeIf { it >= 0L }
                if (data.optBoolean("unchanged")) {
                    error = ""
                } else if (content == null) {
                    error = "服务器没有返回可显示的画面。"
                } else {
                    val stamp = content.toString()
                    if (stamp != last) frame = withContext(Dispatchers.Default) { decodeFrame(content) }
                    last = stamp
                    error = if (frame == null) "画面格式或尺寸不受支持。" else ""
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                manual = null
                error = "画面更新失败。请检查 MCP 服务器。"
                break
            }
            if (live || manual != null) delay(interval)
        } while (live || manual != null)
        } finally {
            if (watch) withContext(NonCancellable) {
                runCatching { request("viewport-unwatch", JSONObject().put("server", source.server).put("uri", source.uri)) }
            }
        }
    }

    val source = current
    PageScaffold(source?.title ?: "MCP 画面", {
        if (current != null) {
            manual = null; input = ""; current = null; frame = null; live = false; error = ""; refresh++
        } else onBack()
    }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (error.isNotBlank()) Text(error, color = colors.danger)
            HButton("刷新", { refresh++ }, compact = true)
            if (source == null) {
                if (sources.isEmpty() && error.isBlank()) Text("连接提供可读资源的 MCP 服务器，或先运行会返回图片的工具。", color = colors.text2)
            } else {
                val pin = McpPreviewSource(source.title, source.server, source.uri, source.tool, source.interactive)
                HButton(if (pinned == pin) "从悬浮卡移除" else "显示到悬浮卡", {
                    McpPreview.pinned.value = if (pinned == pin) null else pin
                }, compact = true)
                ListRow("自动刷新", trailing = { HSwitch(live, { live = it }) })
                if (source.canTrigger) ListRow("资源更新时运行流程", showChevron = true, onClick = {
                    scope.launch {
                        try {
                            val workflows = client?.control("workflows", JSONObject().put("op", "list"))?.optJSONArray("items")
                            bindings = (0 until (workflows?.length() ?: 0)).mapNotNull { workflows?.optJSONObject(it) }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "无法读取联动流程" }
                    }
                })
                if (live) Segmented(listOf(1000L, 2000L, 5000L), interval, { "${it / 1000} 秒" }, { interval = it }, Modifier.fillMaxWidth())
                if (source.interactive && frame?.image != null) {
                    HButton(if (manual == null) "接管画面" else "交还给助手", {
                        if (manual != null) { manual = null; input = ""; return@HButton }
                        scope.launch {
                            busy = true
                            try {
                                val claim = request("viewport-claim", JSONObject().put("server", source.server).put("uri", source.uri))
                                val token = claim.optString("token").takeIf { it.isNotBlank() } ?: error("Missing control token")
                                if (current == source) { zoom = 1f; manual = ManualView(source, token) }
                                else request("viewport-release", JSONObject().put("server", source.server).put("token", token))
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { error = "无法接管。请等助手当前的操作结束后再试。" }
                            finally { busy = false }
                        }
                    }, enabled = !busy, compact = true)
                }
                frame?.let { visibleFrame ->
                    visibleFrame.image?.let { image ->
                        val gesture = Modifier.pointerInput(source, manual != null, image.width, image.height) {
                            if (manual == null) detectTransformGestures { _, _, scale, _ -> zoom = (zoom * scale).coerceIn(1f, 4f) }
                            else detectTapGestures { point ->
                                val scale = min(size.width.toFloat() / image.width, size.height.toFloat() / image.height)
                                if (scale <= 0f) return@detectTapGestures
                                val width = image.width * scale
                                val height = image.height * scale
                                val x = (point.x - (size.width - width) / 2) / width
                                val y = (point.y - (size.height - height) / 2) / height
                                if (x in 0f..1f && y in 0f..1f) send("tap", JSONObject().put("x", x.toDouble()).put("y", y.toDouble()))
                            }
                        }
                        Image(image.asImageBitmap(), "MCP 画面",
                            Modifier.fillMaxWidth().heightIn(max = 510.dp)
                                .aspectRatio(image.width.toFloat() / image.height).then(gesture)
                                .graphicsLayer { scaleX = zoom; scaleY = zoom; clip = true })
                    }
                    if (visibleFrame.text.isNotBlank()) SelectionContainer { Text(visibleFrame.text, color = colors.text) }
                }
                if (manual != null) {
                    HTextField(input, { input = it.take(1024) }, placeholder = "发送到画面中的当前输入框")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HButton("输入", { send("text", JSONObject().put("text", input)) }, compact = true, enabled = !busy && input.isNotBlank())
                        HButton("回车", { send("key", JSONObject().put("key", "Enter")) }, compact = true, enabled = !busy)
                        HButton("上滚", { send("scroll", JSONObject().put("dy", -480)) }, compact = true, enabled = !busy)
                        HButton("下滚", { send("scroll", JSONObject().put("dy", 480)) }, compact = true, enabled = !busy)
                    }
                }
            }
        }
        if (source == null && sources.isNotEmpty()) GroupCard {
            sources.forEachIndexed { index, option ->
                if (index > 0) Hairline()
                ListRow(option.title, subtitle = option.server.ifBlank { "最近工具画面" }, showChevron = true,
                    onClick = { current = option; frame = null; zoom = 1f; error = "" })
            }
        }
    }
    val options = bindings
    if (source != null && options != null) HSheet({ bindings = null }, title = "资源更新时运行") {
        val change: (String?) -> Unit = { id ->
            bindings = null
            scope.launch {
                try {
                    request("resource-rule", JSONObject().put("server", source.server).put("uri", source.uri)
                        .put("workflow", id).put("remove", id == null))
                    toast(contextForToast, if (id == null) "已关闭资源触发" else "已绑定联动流程")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "无法订阅该资源。请检查连接和规则数量。" }
            }
        }
        Column(Modifier.padding(12.dp)) {
            if (options.isEmpty()) Text("请先在联动流程中保存一条流程。", color = colors.text2)
            options.forEach { item -> ListRow(item.optString("title"), onClick = { change(item.optString("id")) }) }
            ListRow("关闭这项触发规则", onClick = { change(null) })
        }
    }
}

private val supportedMime = setOf("image/png","image/jpeg","image/webp","text/plain","text/markdown","application/json")

private fun decodeFrame(frame: JSONObject): Frame? {
    if (frame.optString("kind") == "text") return Frame(text = frame.optString("text").take(24000))
    return McpPreview.decodeImage(frame)?.let { Frame(image = it) }
}
