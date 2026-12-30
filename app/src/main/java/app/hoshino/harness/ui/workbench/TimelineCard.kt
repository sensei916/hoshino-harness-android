package app.hoshino.harness.ui.workbench

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.AppMedia
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun CapsuleAction(id: String, title: String) {
    var generating by remember(id) { mutableStateOf(false) }
    var result by remember(id) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    M4Card {
        M4Heading("接手包", HIcons.Archive)
        M4Note("将项目文本、当前验收结果和接续说明写入私有工作区。排除密钥文件、日志、二进制和构建目录。")
        M4Action(if (generating) "正在检查文件…" else "生成接手包", Modifier.fillMaxWidth(), HIcons.Download,
            active = true, enabled = !generating && id.isNotEmpty()) {
            generating = true
            scope.launch {
                try { result = controlM4(id, "capsule", JSONObject().put("goal", title)); error = "" }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "未能生成，请检查会话工作区和可用空间。" }
                finally { generating = false }
            }
        }
        result?.let { row ->
            val path = row.optString("file")
            M4Note("包含 ${row.optInt("files")} 份文本，跳过 ${row.optInt("skipped")} 项。")
            SelectionContainer { M4Note(path + "\nSHA-256  " + row.optString("sha256")) }
            M4Action("选择分享方式", Modifier.fillMaxWidth(), HIcons.ArrowUp) {
                runCatching { shareCapsule(context, path) }.onFailure { error = "无法读取该文件" }
            }
        }
        if (error.isNotEmpty()) M4Note(error, tint = HoshinoTheme.colors.danger)
    }
}
private fun shareCapsule(context: Context, path: String) {
    val file = M4Client.files.resolve(path)
    require(file.isFile && file.extension == "zip")
    AppMedia(context).shareFile(file, "application/zip")
}

@Composable
internal fun TimelineCard(id: String, revision: Int, active: Boolean, openSession: (String) -> Unit, refresh: () -> Unit) {
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    var items by remember(id) { mutableStateOf(emptyList<JSONObject>()) }
    var problem by remember(id) { mutableStateOf("") }
    var busy by remember(id) { mutableStateOf(false) }
    var selection by remember(id) { mutableLongStateOf(-1) }
    var files by remember(id) { mutableStateOf(emptyList<JSONObject>()) }
    var preview by remember(id) { mutableStateOf<JSONObject?>(null) }
    var undo by remember(id) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(id, revision) {
        try {
            items = controlM4(id, "travel", JSONObject().put("action", "list")).items("items")
            problem = ""
        } catch (e: CancellationException) { throw e } catch (_: Exception) { problem = "未能读取快照" }
    }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = ""
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { problem = "操作未完成。请确认文件未改变、会话可写且当前任务已结束。" }
            finally { busy = false }
        }
    }
    fun request(action: String, seq: Long = selection) = JSONObject().put("seq", seq).put("action", action)
    suspend fun changed(seq: Long) {
        files = controlM4(id, "changes", request("list", seq)).items("files")
        preview = null
        selection = seq
    }
    M4Card {
        M4Heading("历史快照", HIcons.Fork, "${items.size} 个版本")
        M4Note("从选定轮次继续时会新建隔离副本。逐文件回退只支持已经预览的文本。")
        if (items.isEmpty()) M4Note("完成一轮会话后，这里将显示可用的工作区快照。")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = M4Mint)
        if (problem.isNotBlank()) M4Note(problem, tint = c.danger)
        undo?.let { copy ->
            M4Action("撤销刚才的回退", enabled = !busy && !active) {
                perform {
                    val seq = copy.optLong("seq")
                    controlM4(id, "changes", request("undo", seq).put("path",copy.getString("path")).put("expected",copy.getString("digest")))
                    undo = null
                    changed(seq)
                    refresh()
                }
            }
        }
        items.take(50).forEach { row ->
            val seq = row.optLong("seq")
            HorizontalDivider(color = c.line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("第 ${row.optInt("turn")} 轮", style = HoshinoTheme.type.bodyMedium, color = c.text)
                    val time = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(row.optLong("at")))
                    M4Note("${time}  ·  ${row.optInt("files")} 个文件")
                }
                M4Label(if (row.optBoolean("codex")) "DSH + Codex" else "DSH")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                M4Action("比较当前", Modifier.weight(1f), enabled = !busy) { perform { changed(seq) } }
                M4Action("从这里继续", Modifier.weight(1f), HIcons.Fork, active = true, enabled = !busy && !active) {
                    perform {
                        val child = controlM4(id, "travel", request("fork",seq))
                        openSession(child.getString("sessionId"))
                    }
                }
            }
            if (selection == seq) {
                if (files.isEmpty()) M4Note("没有可比较的同名已更改文件。")
                for (item in files) {
                    val path = item.getString("path")
                    M4Action(path, Modifier.fillMaxWidth(), HIcons.File, enabled = !busy) {
                        perform { preview = controlM4(id, "changes", request("preview").put("path",path).put("expected",item.getString("after"))) }
                    }
                    preview?.takeIf { it.optString("path") == path }?.let { p ->
                        TextChangePreview(p.child("diff"))
                        M4Action("回退此文件", Modifier.fillMaxWidth(), enabled = !busy && !active) {
                            perform {
                                undo = controlM4(id,"changes",request("restore").put("path",path).put("expected",p.getString("expected")))
                                changed(seq)
                                refresh()
                            }
                        }
                    }
                }
            }
        }
        if (items.size > 50) M4Note("显示最近 50 个版本")
    }
}

@Composable
internal fun TextChangePreview(diff: JSONObject) {
    val c = HoshinoTheme.colors
    M4Note("从第 ${diff.optInt("line")} 行起，分别显示旧版与当前版的前 25 行变化。")
    for ((key,tone) in listOf("before" to c.danger, "after" to M4Mint)) {
        val lines = diff.optJSONArray(key).strings()
        if (lines.isNotEmpty()) Surface(shape = ModuleShape, color = tone.copy(.10f), modifier = Modifier.fillMaxWidth()) {
            Text(lines.joinToString("\n") { (if (key=="before") "− " else "+ ")+it },
                modifier = Modifier.padding(12.dp).horizontalScroll(rememberScrollState()), color = tone, style = HoshinoTheme.type.codeSmall)
        }
    }
}
