package app.hoshino.harness.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.formatDuration
import app.hoshino.harness.ui.components.formatTokens
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.disclosure

/**
 * m2.32 Ultra 子代理在 Codex 式步骤流里的样子：每个子代理一组，组头「子代理 · 名称」+ 步数 · 耗时 · token，
 * 点开是它自己的步骤（同一套 StepRules 动词摘要与 StepLine 渲染）。在跑的组默认展开，结束后折叠；用户点过以后听用户的。
 */
@Composable
internal fun UltraAgentGroups(item: ChatItem.Subagents, actions: MessageActions, live: Boolean) {
    Column(Modifier.fillMaxWidth()) { item.tasks.forEach { task -> UltraAgentGroup(item.id, task, actions, live) } }
}

/** 子代理的一步 → 步骤流的 Step（复用 StepRules.tool 的动词摘要）。 */
internal fun ultraChildSteps(task: SubTask): List<Step> = task.steps.map { s ->
    val status = when (s.status) { TaskStatus.Running, TaskStatus.Pending -> ToolStatus.Running; TaskStatus.Done -> ToolStatus.Success; TaskStatus.Failed -> ToolStatus.Failed }
    StepRules.tool(ChatItem.Tool("ultra-step:${task.id}:${s.id}", s.name, s.name, s.args, "", status, startedAt = s.elapsedStart ?: 0L, durationMs = s.ms), null)
}

internal fun ultraGroupMeta(task: SubTask): String {
    val parts = ArrayList<String>()
    parts += "${task.steps.size} 步"
    if (task.durationMs > 0) parts += formatDuration(task.durationMs)
    if (task.tokensIn + task.tokensOut > 0) parts += formatTokens(task.tokensIn + task.tokensOut) + " tok"
    if (task.status == TaskStatus.Failed && task.error.isNotBlank()) parts += if (task.error == "timeout") "超时" else if (task.error == "cancelled") "已取消" else "失败"
    return parts.joinToString(" · ")
}

@Composable
private fun UltraAgentGroup(groupId: String, task: SubTask, actions: MessageActions, live: Boolean) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var userOpen by rememberSaveable(groupId + task.id) { mutableStateOf<Boolean?>(null) }
    val running = task.status == TaskStatus.Running || task.status == TaskStatus.Pending
    // 在跑的组默认展开；排队中的不展开（还没有步骤）。
    val open = userOpen ?: (task.status == TaskStatus.Running)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).chatGlass(
                HoshinoShapes.small, emphasized = open, original = Modifier.clip(HoshinoShapes.small),
            ).clickable(role = Role.Button) { userOpen = !open }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when (task.status) {
                    TaskStatus.Running -> StepSpinner(13.dp, c.accent)
                    TaskStatus.Pending -> HIcon(HIcons.Agents, size = 15.dp, tint = c.text3.copy(alpha = 0.6f))
                    TaskStatus.Failed -> HIcon(HIcons.Agents, size = 15.dp, tint = c.danger)
                    TaskStatus.Done -> HIcon(HIcons.Agents, size = 15.dp, tint = c.text3)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text("子代理", style = t.caption.copy(fontWeight = FontWeight.Medium), color = if (task.status == TaskStatus.Failed) c.danger else c.text)
            Text(" · " + task.title, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(if (task.status == TaskStatus.Pending) "排队中" else ultraGroupMeta(task), style = t.footnote, color = if (task.status == TaskStatus.Failed) c.danger else c.text3, maxLines = 1)
            if (live && task.status == TaskStatus.Running) {
                task.elapsedStart?.let { start ->
                    Spacer(Modifier.width(4.dp))
                    LiveElapsedTimer(start, t.footnote, c.text3)
                }
            }
            Spacer(Modifier.width(4.dp))
            HIcon(HIcons.ChevronRight, size = 14.dp, tint = c.text3, modifier = Modifier.disclosure(open))
        }
        if (open) {
            val line = c.line
            Column(
                Modifier.fillMaxWidth().padding(start = 9.dp)
                    .drawBehind { drawLine(line, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 1.dp.toPx()) }
                    .padding(start = 12.dp),
            ) {
                val steps = ultraChildSteps(task)
                if (steps.isEmpty()) Text(if (task.status == TaskStatus.Pending) "排队中：等前面的子代理让出空位" else if (running) "正在思考…" else "没有调用工具，直接给出了结果", style = t.footnote, color = c.text3, modifier = Modifier.padding(vertical = 4.dp))
                steps.forEach { StepLine(it, actions, live && it.state == StepState.Running) }
            }
        }
    }
}
