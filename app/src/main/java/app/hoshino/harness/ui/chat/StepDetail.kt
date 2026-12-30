package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.conversationLinks
import app.hoshino.harness.ui.components.wrappableAddress
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

internal val OUTPUT_KINDS = setOf(StepKind.Command, StepKind.Read, StepKind.List, StepKind.Search)

@Composable
internal fun MetaText(step: Step) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val m = Regex("^\\+(\\d+) −(\\d+)$").find(step.meta)
    if (m != null) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = c.success)) { append("+" + m.groupValues[1]) }
                append(" ")
                withStyle(SpanStyle(color = c.danger)) { append("−" + m.groupValues[2]) }
            },
            style = t.codeSmall, maxLines = 1,
        )
    } else Text(step.meta, style = t.footnote, color = if (step.metaBad) c.danger else c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

internal fun hasDetail(step: Step): Boolean = when (val item = step.item) {
    is ChatItem.Thinking -> item.text.isNotBlank()
    is ChatItem.Terminal -> true
    is ChatItem.Tool -> true
    is ChatItem.Diff -> true
    is ChatItem.Approval -> item.decision == null || item.detail.isNotBlank() || item.command.isNotBlank()
    is ChatItem.Question -> true
    else -> true
}

@Composable
internal fun StepDetail(step: Step, actions: MessageActions) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    when (val item = step.item) {
        is ChatItem.Thinking -> SelectionContainer {
            Text(remember(item.content.length) { item.text.take(8000) }, style = t.caption, color = c.text2)
        }
        is ChatItem.Terminal -> {
            CommandBlock(item.command, item.output, item.status == ToolStatus.Denied, item.outputTruncated, item.outputLength, item.callId, live = item.status == ToolStatus.Running)
        }
        is ChatItem.Tool -> {
            step.diff?.let { DiffBlock(it, actions) }
            if (step.diff == null) ToolIoBlock(item)
        }
        is ChatItem.Diff -> DiffBlock(item, actions)
        is ChatItem.Approval -> ApprovalInline(item, actions.onApprove)
        is ChatItem.Question -> QuestionBody(item, actions.onAnswer)
        is ChatItem.Todos -> TodoCard(item)
        is ChatItem.Subagents -> if (item.id.startsWith(app.hoshino.harness.core.UltraProgress.PREFIX)) UltraAgentGroups(item, actions, step.state == StepState.Running) else SubagentCard(item, actions.onOpenSubTask)
        is ChatItem.GoalCard -> GoalCardView(item, actions.onOpenGoals)
        is ChatItem.ScheduleCard -> ScheduleCardView(item, actions.onOpenSchedules)
        else -> Unit
    }
}

/** 等宽代码底（fill 实色、12 圆角）。 */
@Composable
internal fun CodeSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = HoshinoTheme.colors
    Box(modifier.fillMaxWidth().chatGlass(HoshinoShapes.small, c.fill, original = Modifier.clip(HoshinoShapes.small).background(c.fill)).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp)) { content() }
}

/** 命令 + 输出尾部（Codex：只预览末尾几行，前面「… 前 N 行」；运行中实时滚动）。 */
@Composable
private fun CommandBlock(command: String, output: String, denied: Boolean, truncated: Boolean, total: Long, callId: String?, live: Boolean) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val context = LocalContext.current
    val keep = if (live) 6 else 12
    val preview = remember(output, keep) { OutputPreview.tail(output, keep) }
    var all by remember { mutableStateOf(false) }
    CodeSurface {
        Column {
            Text("$ " + command.trim(), style = t.codeSmall, color = c.text, softWrap = false)
            if (denied) Text("命令已被拒绝，未执行。", style = t.codeSmall, color = c.warning)
            if (preview.omitted > 0 || truncated) Text("… 前 ${if (truncated) "更多" else preview.omitted.toString()} 行", style = t.codeSmall, color = c.text3)
            if (preview.lines.isNotEmpty()) SelectionContainer { Text(preview.lines.joinToString("\n"), style = t.codeSmall, color = c.text2, softWrap = false) }
            else if (!live && !denied) Text("（无输出）", style = t.codeSmall, color = c.text3)
        }
    }
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DetailLink("复制") { copyToClipboard(context, "$ $command\n$output") }
        if (preview.omitted > 0 || truncated) DetailLink(if (truncated && callId != null) "完整输出" else "全部输出") { all = true }
    }
    if (all) {
        val sessionId = LocalChatSessionId.current
        if (truncated && callId != null && sessionId.isNotBlank()) FullOutputSheet(sessionId, callId) { all = false }
        else TextSheet("命令输出", "$ $command\n$output") { all = false }
    }
    if (truncated && callId == null) Text("输出共 $total 字符，内存仅保留末尾 64 KiB", style = t.footnote, color = c.text3, modifier = Modifier.padding(top = 2.dp))
}

/** 插件 / 内置工具：参数一行摘要 + 结果尾部。 */
@Composable
private fun ToolIoBlock(item: ChatItem.Tool) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val context = LocalContext.current
    val args = remember(item.input) { prettyArgs(item.input) }
    val links = remember(item.input) { conversationLinks(item.input).map { it.link }.distinctBy { it.url }.take(5) }
    val preview = remember(item.output) { OutputPreview.tail(item.output, 8) }
    var all by remember { mutableStateOf(false) }
    CodeSurface {
        Column {
            Text(item.name, style = t.codeSmall.copy(fontWeight = FontWeight.SemiBold), color = c.text)
            if (args.isNotEmpty()) Text(args, style = t.codeSmall, color = c.text2, softWrap = false)
            if (preview.lines.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                if (preview.omitted > 0) Text("… 前 ${preview.omitted} 行", style = t.codeSmall, color = c.text3)
                SelectionContainer { Text(preview.lines.joinToString("\n"), style = t.codeSmall, color = c.text2, softWrap = false) }
            }
        }
    }
    links.forEach { link ->
        Column(
            Modifier.fillMaxWidth().padding(top = 6.dp)
                .chatGlass(HoshinoShapes.small, c.fill, original = Modifier.clip(HoshinoShapes.small).background(c.fill)).padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(wrappableAddress(link.url), style = t.codeSmall, color = c.text2)
            DetailLink("复制链接") { copyToClipboard(context, link.url) }
        }
    }
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DetailLink("复制") { copyToClipboard(context, "参数\n${item.input}\n\n结果\n${item.output}") }
        if (preview.omitted > 0 || item.outputTruncated || item.inputLength > item.input.length) DetailLink("全部") { all = true }
    }
    if (all) {
        val sessionId = LocalChatSessionId.current
        if (item.outputTruncated && item.callId != null && sessionId.isNotBlank()) FullOutputSheet(sessionId, item.callId) { all = false }
        else TextSheet(item.name, "参数\n${item.input}\n\n结果\n${item.output}") { all = false }
    }
}

/** 参数 JSON → 每个字段一行「键: 值」（最多 6 行，每行 80 字）。 */
internal fun prettyArgs(input: String): String {
    val o = runCatching { org.json.JSONObject(input) }.getOrNull() ?: return input.lineSequence().take(6).joinToString("\n") { StepRules.clip(it, 80) }
    val out = ArrayList<String>()
    val keys = o.keys()
    while (keys.hasNext() && out.size < 6) { val k = keys.next(); out.add("$k: " + StepRules.clip(o.opt(k).toString(), 80)) }
    if (o.length() > 6) out.add("… 另 ${o.length() - 6} 项")
    return out.joinToString("\n")
}

@Composable
internal fun DetailLink(text: String, onClick: () -> Unit) {
    Text(
        text, style = HoshinoTheme.type.footnote.copy(fontWeight = FontWeight.Medium), color = HoshinoTheme.colors.accent,
        modifier = Modifier.chatGlass(HoshinoShapes.small, HoshinoTheme.colors.accent.copy(alpha = 0.16f), original = Modifier.clip(HoshinoShapes.small))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = if (HoshinoTheme.ambientGlass) 8.dp else 0.dp),
    )
}

@Composable
private fun TextSheet(title: String, text: String, onDismiss: () -> Unit) {
    val c = HoshinoTheme.colors
    val context = LocalContext.current
    HSheet(onDismiss = onDismiss, title = title) {
        Row(Modifier.padding(horizontal = 20.dp)) { HButton("复制全文", { copyToClipboard(context, text) }, compact = true) }
        Spacer(Modifier.height(8.dp))
        SelectionContainer {
            Text(text.take(200_000), style = HoshinoTheme.type.codeSmall, color = c.text, modifier = Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp))
        }
    }
}
