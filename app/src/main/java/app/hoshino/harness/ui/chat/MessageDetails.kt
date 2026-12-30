// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ShimmerText
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.ThinProgress
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/** 按需从 dsh 会话日志读取完整输出；分块懒渲染，关闭即释放。 */
@Composable
internal fun FullOutputSheet(sessionId: String, callId: String, onDismiss: () -> Unit) {
    val c = HoshinoTheme.colors
    val context = LocalContext.current
    var chunks by remember { mutableStateOf<List<String>?>(null) }
    var file by remember { mutableStateOf<java.io.File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sessionId, callId) {
        runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val f = app.hoshino.harness.core.Hoshino.client.fullToolOutput(sessionId, callId) ?: error("会话日志中没有找到这次调用的完整输出")
                val out = ArrayList<String>()
                f.bufferedReader().use { r -> val buf = CharArray(8192); var total = 0L; while (true) { val n = r.read(buf); if (n < 0) break; out.add(String(buf, 0, n)); total += n; if (total >= 32L * 1024 * 1024) { out.add("\n…（超过 32 MiB，其余请分享为文件查看）"); break } } }
                f to out
            }
        }.onSuccess { (f, out) -> file = f; chunks = out }.onFailure { error = it.message ?: "读取失败" }
    }
    HSheet(onDismiss = onDismiss, title = "完整输出") {
        when {
            error != null -> Text(error!!, style = HoshinoTheme.type.caption, color = c.danger)
            chunks == null -> ShimmerText("正在从会话日志读取…", HoshinoTheme.type.caption)
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    file?.let { f -> HButton("分享为文件", { runCatching { app.hoshino.harness.core.AppMedia(context).shareFile(f) } }, compact = true) }
                }
                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp).chatGlass(HoshinoShapes.small, c.surface2, original = Modifier.background(c.surface2)).padding(10.dp)) {
                    items(chunks!!.size) { i -> Text(chunks!![i], style = HoshinoTheme.type.codeSmall, color = c.text) }
                }
            }
        }
    }
}

// ------------------------------------------------------------ 子代理 / Workflow

@Composable
internal fun SubagentCard(item: ChatItem.Subagents, onOpen: (SubTask) -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val done = item.tasks.count { it.status == TaskStatus.Done }
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            HIcon(HIcons.Agents, size = 16.dp, tint = c.text2)
            Spacer(Modifier.width(8.dp))
            Text(item.title, style = t.bodyMedium, color = c.text, modifier = Modifier.weight(1f))
            Text("$done/${item.tasks.size}", style = t.codeSmall, color = c.text3)
        }
        item.tasks.forEach { task ->
            Hairline()
            Row(
                Modifier.fillMaxWidth().chatActionGlass().clickable { onOpen(task) }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskStatusIcon(task.status)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Tag(task.agent)
                        Spacer(Modifier.width(6.dp))
                        Text(task.title, style = t.caption, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(6.dp))
                    ThinProgress(task.progress, color = if (task.status == TaskStatus.Failed) c.danger else if (task.status == TaskStatus.Done) c.success else c.accent)
                }
                Spacer(Modifier.width(8.dp))
                HIcon(HIcons.ChevronRight, size = 16.dp, tint = c.text3)
            }
        }
    }
}

@Composable
fun TaskStatusIcon(status: TaskStatus) {
    val c = HoshinoTheme.colors
    when (status) {
        TaskStatus.Running -> Spinner(14.dp)
        TaskStatus.Done -> Box(Modifier.size(14.dp).clip(CircleShape).background(c.success), contentAlignment = Alignment.Center) {
            HIcon(HIcons.Check, size = 10.dp, tint = c.onAccent)
        }
        TaskStatus.Failed -> StatusDot(c.danger, size = 10.dp)
        TaskStatus.Pending -> Box(Modifier.size(14.dp).clip(CircleShape).border(1.5.dp, c.text3, CircleShape))
    }
}

@Composable
fun SubTaskSheet(task: SubTask, onDismiss: () -> Unit) {
    val c = HoshinoTheme.colors
    HSheet(onDismiss = onDismiss, title = "${task.agent} · ${task.title}") {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            TaskStatusIcon(task.status)
            Spacer(Modifier.width(8.dp))
            Text(task.status.label, style = HoshinoTheme.type.caption, color = c.text2)
            Spacer(Modifier.width(12.dp))
            Text("${(task.progress * 100).toInt()}%", style = HoshinoTheme.type.codeSmall, color = c.text3)
        }
        Spacer(Modifier.height(12.dp))
        Text("轨迹", style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(6.dp))
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().hairlineCard(c.surface2, c.line).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            task.log.forEachIndexed { i, l ->
                Row {
                    Text("${i + 1}".padStart(2), style = HoshinoTheme.type.codeSmall, color = c.text3)
                    Spacer(Modifier.width(10.dp))
                    Text(l, style = HoshinoTheme.type.codeSmall, color = c.text)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ------------------------------------------------------------ 审批

// ------------------------------------------------------------ ask_user_question

/** m2.29：提问内联在步骤流里（不再单独成卡）：问题 + 选项 + 自由输入 + 提交。 */
@Composable
internal fun QuestionBody(item: ChatItem.Question, onAnswer: (String, String) -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var selected by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
    var free by rememberSaveable(item.id + "free") { mutableStateOf("") }
    val options = remember(item.options) { item.options.sortedByDescending { it.recommended } }
    Column(Modifier.fillMaxWidth()) {
        if (item.header.isNotBlank() && item.header != "需要你的输入") Text(item.header, style = t.footnote, color = c.text3)
        Text(item.question, style = t.bodyMedium, color = c.text)
        Spacer(Modifier.height(10.dp))
        val answered = item.answer
        if (answered != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HIcon(HIcons.Check, size = 16.dp, tint = c.success)
                Spacer(Modifier.width(6.dp))
                Text("已回答：$answered", style = t.caption, color = c.text2)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { o ->
                    val sel = selected == o.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .chatGlass(
                                HoshinoShapes.small, if (sel) c.accent.copy(alpha = 0.35f) else c.surface,
                                emphasized = sel,
                                original = Modifier.clip(HoshinoShapes.small).background(if (sel) c.accentSoft else c.fill)
                                    .border(1.dp, if (sel) c.accent else Color.Transparent, HoshinoShapes.small),
                            )
                            .clickable { selected = o.id; free = "" }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(16.dp).chatGlass(
                                CircleShape, if (sel) c.accent.copy(alpha = 0.42f) else c.surface, emphasized = sel,
                                original = Modifier.clip(CircleShape).border(1.5.dp, if (sel) c.accent else c.text3, CircleShape),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (sel) Box(Modifier.size(8.dp).clip(CircleShape).background(c.accent))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(o.label, style = t.body, color = c.text)
                                if (o.recommended) {
                                    Spacer(Modifier.width(6.dp))
                                    Tag("推荐", color = c.accent, bg = c.accentSoft)
                                }
                            }
                            if (o.description.isNotEmpty()) Text(o.description, style = t.caption, color = c.text3)
                        }
                    }
                }
                if (item.allowFreeText) {
                    HTextField(free, { free = it; if (it.isNotEmpty()) selected = null }, placeholder = "或输入你的回答…")
                }
                val answer = selected?.let { id -> options.firstOrNull { it.id == id }?.label } ?: free.trim().ifEmpty { null }
                HButton(
                    "提交",
                    { if (answer != null) onAnswer(item.id, answer) },
                    Modifier.align(Alignment.End),
                    style = BtnStyle.Primary,
                    enabled = answer != null,
                    compact = true,
                )
            }
        }
    }
}
