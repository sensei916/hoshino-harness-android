package app.hoshino.harness.ui.workbench

import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hoshino.harness.core.DeliveredFile
import app.hoshino.harness.ui.chat.DeliveredFiles
import app.hoshino.harness.ui.preview.GlbLoader
import app.hoshino.harness.ui.preview.GlbMesh
import app.hoshino.harness.ui.preview.GlbViewer
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val labels = mapOf(
    "READY" to "待执行", "RUNNING" to "运行中", "PASSED" to "已通过", "MERGED" to "已合并",
    "BLOCKED_WITH_DIAGNOSTIC" to "需检查", "PAUSED" to "已暂停", "CANCELLED" to "已取消", "ROLLED_BACK" to "已回滚"
)

private fun timeOf(ms: Long) = SimpleDateFormat("M月d日  HH:mm", Locale.CHINA).format(Date(ms))

@Composable
internal fun MorningBriefScreen(id: String, revision: Int) {
    var rows by remember(id) { mutableStateOf<List<JSONObject>?>(null) }
    var detail by remember(id) { mutableStateOf<JSONObject?>(null) }
    var selected by remember(id) { mutableStateOf("") }
    var issue by remember(id) { mutableStateOf("") }
    var working by remember(id) { mutableStateOf(false) }
    var refresh by remember(id) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, revision, refresh, selected) {
        try {
            do {
                val items = controlM4(id, "missions").items("items")
                val run = items.firstOrNull { it.optString("id") == selected } ?: items.firstOrNull()
                rows = items
                detail = run?.let {
                    controlM4(id, "missions", JSONObject().put("action", "brief").put("id", it.getString("id")))
                }
                if (detail == null || detail?.optBoolean("finished") == true || detail?.optBoolean("paused") == true) break
                delay(2500)
            } while (true)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "晨报暂时无法同步。请检查内核连接后刷新。" }
    }
    val list = rows
    if (issue.isNotEmpty()) M4Note(issue, tint = HoshinoTheme.colors.warning)
    if (list.isNullOrEmpty()) {
        M4Card {
            M4Heading("任务晨报", HIcons.Layers)
            M4Note(if (list == null) "正在核对本机记录…" else "这个会话还没有夜间任务。回到聊天，试试「创建夜间任务，先运行单元测试，然后核对产物」。")
        }
        return
    }
    if (list.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { row ->
            val run = row.optString("id")
            M4Action(row.optString("title").take(18), active = run == detail?.optString("id"), enabled = !working) {
                selected = run
                issue = ""
                detail = null
            }
        }
    }
    val report = detail ?: return
    MorningBriefContent(report, working, { action, node ->
        if (!working) scope.launch {
            working = true
            issue = ""
            try {
                controlM4(id, "missions", JSONObject().put("action", action).put("id", report.getString("id")).put("node", node))
                refresh++
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "操作未确认。请先刷新状态，检查主分支、依赖和交集测试记录。" }
            finally { working = false }
        }
    }) { node, file ->
        VerifiedFile(id, report.getString("id"), node, file)
    }
}

@Composable
internal fun MorningBriefContent(
    report: JSONObject, busy: Boolean = false, act: (String, String?) -> Unit = { _, _ -> },
    artifact: @Composable (String, JSONObject) -> Unit = { _, f -> M4Note(f.optString("path")) }
) {
    val c = HoshinoTheme.colors
    val nodes = report.items("nodes")
    val done = report.optInt("done")
    val blocked = report.optInt("blocked")
    val active = nodes.any { it.optString("phase") == "RUNNING" }
    val paused = report.optBoolean("paused")
    M4Card(Modifier.testTag("mission-brief")) {
        M4Heading("任务晨报", HIcons.Layers, timeOf(report.optLong("created")))
        Text(report.optString("title"), color = c.text, style = HoshinoTheme.type.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric(Modifier.weight(1f), "已通过", done.toString() + " / " + nodes.size, true)
            Metric(Modifier.weight(1f), "需检查", blocked.toString(), false)
            Metric(Modifier.weight(1f), "用量", countText(report.optLong("tokens")), false)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            nodes.forEach {
                val tint = when (it.optString("phase")) {
                    "PASSED", "MERGED" -> M4Mint
                    "RUNNING" -> M4Blue
                    "BLOCKED_WITH_DIAGNOSTIC" -> c.warning
                    else -> c.edge
                }
                Spacer(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(8.dp)).background(tint))
            }
        }
        val saved = report.optLong("saved")
        M4Note("本机恢复 " + nodes.sumOf { it.optInt("recovered") } + " 次  ·  估算节省 " + countText(saved) + " tokens（按 o200k 统计工具输出）")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!report.optBoolean("finished")) {
                M4Action(if (paused) "继续任务" else "暂停任务", Modifier.weight(1f), enabled = !busy) {
                    act(if (paused) "resume" else "pause", null)
                }
            }
            if (nodes.any { it.has("worktree") && it.optString("phase") == "PASSED" })
                M4Action("合并已通过副本", Modifier.weight(1f).testTag("mission-merge"), HIcons.Fork, active = true,
                    enabled = !active && !busy) { act("merge", null) }
        }
    }
    nodes.forEachIndexed { i, n ->
        key(report.optString("id"), n.optString("id")) {
            NodeCard(i, n, busy || active, act, artifact)
        }
    }
}

@Composable
private fun Metric(modifier: Modifier, caption: String, value: String, good: Boolean) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(value, color = if (good) M4Mint else HoshinoTheme.colors.text,
            fontWeight = FontWeight.SemiBold, fontSize = 22.sp, maxLines = 1)
        M4Note(caption)
    }
}

@Composable
private fun NodeCard(i: Int, node: JSONObject, busy: Boolean, act: (String, String?) -> Unit,
                     artifact: @Composable (String, JSONObject) -> Unit) {
    val c = HoshinoTheme.colors
    val phase = node.optString("phase")
    val passed = phase in setOf("PASSED", "MERGED")
    val blocked = phase == "BLOCKED_WITH_DIAGNOSTIC"
    var more by remember { mutableStateOf(blocked) }
    val id = node.optString("id")
    M4Card(Modifier.testTag("node-" + id)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            val tint = if (passed) M4Mint else if (blocked) c.warning else M4Blue
            M4Dot(tint)
            Text((i + 1).toString().padStart(2, '0') + "  " + node.optString("title"),
                modifier = Modifier.weight(1f), style = HoshinoTheme.type.bodyMedium, color = c.text,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            M4Label(labels[phase] ?: phase, tint)
        }
        val ms = node.optLong("elapsedMs")
        M4Note("进度 " + node.optInt("step") + "/" + node.optInt("steps") + "  ·  " +
            (if (ms < 1000) ms.toString() + " ms" else String.format(Locale.ROOT, "%.1f 秒", ms / 1000.0)) +
            "  ·  " + countText(node.optLong("spent")) + " tokens")
        if (blocked) M4Note(node.optString("reason", "等待核对"), tint = c.warning)
        val files = node.items("outputs")
        files.forEach { artifact(id, it) }
        if (more) {
            val commit = node.optString("commit", "").takeUnless { it == "null" }.orEmpty()
            if (commit.isNotEmpty()) M4Note("提交  " + commit.take(12))
            if (node.has("slot")) M4Note("虚拟屏  " + node.optInt("slot"))
            if (node.has("diagnostic")) M4Note("诊断编号  " + node.optString("diagnostic").take(14))
            if (node.has("worktree")) M4Note("隔离副本  " + node.optString("worktree"))
            val accounts = node.child("account")
            for (key in accounts.keys().asSequence().toList()) {
                if (accounts.optLong(key) > 0) M4Note((if (key == "local") "本地" else key) + "  ·  " + accounts.optLong(key) + " tokens")
            }
            node.items("metrics").forEach { data ->
                val line = data.keys().asSequence().filter { data.optDouble(it, 0.0) != 0.0 }.joinToString("  ·  ") { it + " " + data.opt(it) }
                if (line.isNotBlank()) M4Note(line)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            M4Action(if (more) "收起" else "执行明细", Modifier.testTag("mission-info-" + id)) { more = !more }
            if (node.has("worktree") && phase != "MERGED" && phase != "ROLLED_BACK" && !node.optBoolean("hasPending")) {
                M4Action("回滚副本", enabled = !busy) { act("rollback", id) }
            }
        }
    }
}

@Composable
private fun VerifiedFile(sid: String, run: String, node: String, record: JSONObject) {
    val path = record.getString("path")
    val key = record.getString("sha256")
    val pm = LocalContext.current.packageManager
    var media by remember(key) { mutableStateOf<Any?>(null) }
    var row by remember(key) { mutableStateOf<DeliveredFile?>(null) }
    var issue by remember(key) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    M4Action(path.substringAfterLast('/'), Modifier.fillMaxWidth(), HIcons.Image, active = true) {
        scope.launch {
            issue = ""
            try {
                val result = controlM4(sid, "missions", JSONObject().put("action", "artifact").put("id", run)
                    .put("node", node).put("path", path))
                val file = withContext(Dispatchers.IO) { M4Client.files.resolve(result.getString("path")) }
                check(result.getString("sha256") == key)
                media = withContext(Dispatchers.IO) {
                    when (file.extension.lowercase()) {
                        "glb" -> { require(file.length() in 36..48L*1024*1024); GlbLoader(file.readBytes()).parse() }
                        "mp4", "webm", "m4v", "mov" -> extractMovie(file)
                        "apk" -> {
                            @Suppress("DEPRECATION")
                            val info = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                            if (info != null) info.packageName + "  ·  " + info.versionName + "  ·  " + info.longVersionCode else "无法读取安装包信息"
                        }
                        else -> null
                    }
                }
                row = DeliveredFile(key, sid, result.getString("path"), file.name, file.length())
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "文件已变化或暂时无法预览。请刷新记录后重试。" }
        }
    }
    when (val v = media) {
        is GlbMesh -> GlbViewer(v)
        is MovieFrames -> MediaFrameScrubber(v)
        is String -> M4Note(v)
    }
    if (issue.isNotEmpty()) M4Note(issue, tint = HoshinoTheme.colors.warning)
    row?.let { DeliveredFiles(listOf(it)) }
}
