package app.hoshino.harness.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.approvalChoices
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.conversationLinks
import app.hoshino.harness.ui.components.wrappableAddress
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.disclosure
import app.hoshino.harness.ui.theme.reveal

/**
 * m2.29 Codex 式步骤流（一轮一个，取代 m2.25 的「过程」折叠卡）。
 *
 * - 进行中：每步一行（图标 + 动词式摘要 + 附注 + 耗时/状态），正在跑的那步转圈、计时、命令实时显示输出尾部；
 *   审批 / 提问 / 待确认的改动内联在流里、常驻展开。
 * - 结束后：自动折叠成一行「已完成 N 步 · 用时 1m 23s」，点开看每一步；每步再点开看详情（推理、命令输出、diff、参数与结果）。
 * - 动画只有：展开内容淡入下落（[reveal]）与箭头旋转（[disclosure]），都在 graphicsLayer；计时只重组那一小段文字。
 */
@Composable
internal fun StepStream(row: ChatRow.ProcessRow, actions: MessageActions, display: String = "collapsed") {
    val c = HoshinoTheme.colors
    val entries = remember(row.items) { StepRules.stream(row.items) }
    val summary = remember(entries, row.live) { StepRules.summary(entries, row.live) }
    // null = 自动：进行中 / 等你处理 时展开，结束后折叠（「展开」偏好则保持展开）。
    var userOpen by rememberSaveable(row.turnKey) { mutableStateOf<Boolean?>(null) }
    val auto = summary.running || summary.waiting || display == "expanded"
    val open = if (summary.waiting) true else userOpen ?: auto
    val hasSteps = summary.steps > 0
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp)) {
        if (hasSteps || summary.running) {
            StreamHeader(row, summary, open, onToggle = { userOpen = !open })
        }
        if (open) {
            Column(Modifier.fillMaxWidth().reveal()) {
                if (summary.autoApproved > 0) Text(
                    "无审批模式 · 自动放行 ${summary.autoApproved} 次（已记入审计日志）",
                    style = HoshinoTheme.type.footnote, color = c.text3,
                    modifier = Modifier.padding(start = 28.dp, top = 2.dp, bottom = 4.dp),
                )
                entries.forEach { e ->
                    key(e.key) {
                        when (e) {
                            is StreamEntry.StepEntry -> StepLine(e.step, actions, live = row.live)
                            is StreamEntry.Text -> InterimReply(e.item)
                            is StreamEntry.Note -> Text(e.item.text, style = HoshinoTheme.type.footnote, color = c.text3, modifier = Modifier.padding(start = 28.dp, top = 4.dp, bottom = 4.dp))
                        }
                    }
                }
            }
        } else {
            // 折叠时只把停止提示等系统提示留在外面（不计步数，也不该被藏起来）。
            entries.filterIsInstance<StreamEntry.Note>().forEach { n ->
                Text(n.item.text, style = HoshinoTheme.type.footnote, color = c.text3, modifier = Modifier.padding(start = 28.dp, top = 2.dp))
            }
        }
    }
}

@Composable
private fun StreamHeader(row: ChatRow.ProcessRow, summary: StreamSummary, open: Boolean, onToggle: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp)
            .chatGlass(HoshinoShapes.small, emphasized = open, original = Modifier.clip(HoshinoShapes.small))
            .clickable(role = Role.Button, onClickLabel = if (open) "收起步骤" else "展开步骤", onClick = onToggle)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when {
                summary.running && !summary.waiting -> StepSpinner(13.dp, c.accent)
                else -> HIcon(HIcons.ChevronRight, size = 14.dp, tint = c.text3, modifier = Modifier.disclosure(open))
            }
        }
        Spacer(Modifier.width(8.dp))
        val start = row.elapsedStart ?: firstStart(row)
        val finished = row.measuredDuration ?: when {
            row.durationMs > 0 -> row.durationMs
            row.finishedAt > 0 && row.startedAt > 0 -> row.finishedAt - row.startedAt
            else -> fallbackDuration(row)
        }
        val ticking = row.live && start != null
        Text(
            summary.title(if (ticking) 0 else finished),
            modifier = Modifier.weight(1f, fill = false),
            style = t.caption,
            color = c.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (row.live && start != null) {
            Spacer(Modifier.width(8.dp))
            LiveElapsedTimer(start, t.footnote, c.text3)
        }
    }
}

private fun firstStart(row: ChatRow.ProcessRow): Long? = row.items.mapNotNull {
    when (it) {
        is ChatItem.Thinking -> it.startedAt
        is ChatItem.Tool -> it.startedAt
        is ChatItem.Terminal -> it.startedAt
        else -> null
    }?.takeIf { value -> value > 0 }
}.minOrNull()

/** 没有轮次时间时：各步耗时之和（回放的旧会话）。 */
private fun fallbackDuration(row: ChatRow.ProcessRow): Long = row.items.sumOf {
    when (it) { is ChatItem.Thinking -> it.durationMs; is ChatItem.Tool -> it.durationMs; is ChatItem.Terminal -> it.durationMs; else -> 0L }
}

@Composable
private fun InterimReply(item: ChatItem.Assistant) {
    Box(Modifier.fillMaxWidth().padding(start = 28.dp, top = 2.dp, bottom = 6.dp)) {
        MarkdownText(item.content, Modifier.fillMaxWidth())
    }
}

internal fun StepKind.icon(): ImageVector = when (this) {
    StepKind.Think -> HIcons.Bulb
    StepKind.Screen -> HIcons.Eye
    StepKind.Tap -> HIcons.Tap
    StepKind.Type -> HIcons.Keyboard
    StepKind.Command -> HIcons.Terminal
    StepKind.Read -> HIcons.File
    StepKind.Edit -> HIcons.Edit
    StepKind.Search -> HIcons.Search
    StepKind.List -> HIcons.Folder
    StepKind.Web -> HIcons.Globe
    StepKind.Tool -> HIcons.Plug
    StepKind.Agents -> HIcons.Agents
    StepKind.Plan -> HIcons.ListIcon
    StepKind.Approval -> HIcons.Shield
    StepKind.Question -> HIcons.Question
    StepKind.Card -> HIcons.Target
}

/** 单独一步（不在一轮的步骤流里时，例如只读轨迹视图），样式与流里一致。 */
@Composable
internal fun StandaloneStep(item: ChatItem, actions: MessageActions) {
    val step = remember(item) { StepRules.of(item) }
    StepLine(step, actions, live = false)
}

/**
 * 一步一行：图标（进行中 = 蓝色转圈；失败 = 红；等你 = 橙）+ 动词（墨色中粗）+ 对象（次要色，命令与路径用等宽）
 * + 附注（+12 −3 / 退出码）+ 耗时。有详情的行可点开；等你处理的行常驻展开。
 */
@Composable
internal fun StepLine(step: Step, actions: MessageActions, live: Boolean) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val detail = hasDetail(step)
    // 命令在跑时自动露出输出尾部；用户点过以后听用户的。
    var userOpen by rememberSaveable(step.id) { mutableStateOf<Boolean?>(null) }
    val autoOpen = step.needsUser || step.state == StepState.Running && step.kind in OUTPUT_KINDS && step.item is ChatItem.Terminal ||
        // m2.32：Ultra 子代理组在跑时展开，看得到每个子代理在做什么。
        step.state == StepState.Running && (step.item as? ChatItem.Subagents)?.id?.startsWith(app.hoshino.harness.core.UltraProgress.PREFIX) == true
    val open = detail && (step.needsUser || (userOpen ?: autoOpen))
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 34.dp).clip(HoshinoShapes.small)
                .then(if (detail && !step.needsUser) Modifier.chatActionGlass(emphasized = open)
                    .clickable(role = Role.Button) { userOpen = !open } else Modifier)
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                when (step.state) {
                    StepState.Running -> StepSpinner(13.dp, c.accent)
                    StepState.Failed, StepState.Denied -> HIcon(step.kind.icon(), size = 16.dp, tint = c.danger)
                    StepState.Waiting -> HIcon(step.kind.icon(), size = 16.dp, tint = c.warning)
                    StepState.Done -> HIcon(step.kind.icon(), size = 16.dp, tint = c.text3)
                }
            }
            Spacer(Modifier.width(8.dp))
            val mono = step.kind == StepKind.Command || step.kind == StepKind.Read || step.kind == StepKind.Edit || step.kind == StepKind.List
            val title = remember(step, c) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = if (step.state == StepState.Failed || step.state == StepState.Denied) c.danger else c.text, fontWeight = FontWeight.Medium)) { append(step.verb) }
                    if (step.target.isNotEmpty()) {
                        append(" ")
                        withStyle(if (mono) SpanStyle(color = c.text2, fontFamily = t.code.fontFamily, fontSize = t.code.fontSize) else SpanStyle(color = c.text2)) { append(step.target) }
                    }
                }
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = t.caption, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (step.meta.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    MetaText(step)
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                live && step.state == StepState.Running && step.startedAt > 0 -> LiveElapsedTimer(step.startedAt, t.footnote, c.text3)
                step.state == StepState.Failed -> Text("失败" + formatStepDuration(step.durationMs).let { if (it.isEmpty()) "" else " · $it" }, style = t.footnote, color = c.danger)
                step.durationMs > 0 -> Text(formatStepDuration(step.durationMs), style = t.footnote, color = c.text3)
            }
            if (detail && !step.needsUser) {
                Spacer(Modifier.width(2.dp))
                HIcon(HIcons.ChevronRight, size = 12.dp, tint = c.text3, modifier = Modifier.disclosure(open))
            }
        }
        if (live && step.state == StepState.Running) {
            val lastProgress = when (val item = step.item) {
                is ChatItem.Tool -> item.lastProgressAt
                is ChatItem.Terminal -> item.lastProgressAt
                is ChatItem.Thinking -> item.lastProgressAt
                else -> 0L
            }
            if (lastProgress > 0) WaitingForStep(lastProgress, showOutput = detail && !open, onOpen = { userOpen = true })
        }
        if (open) {
            Box(
                Modifier.fillMaxWidth().padding(start = 9.dp).reveal()
                    .drawBehind { drawLine(c.line, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 1.dp.toPx()) }
                    .padding(start = 19.dp, top = 2.dp, bottom = 8.dp),
            ) { Column(Modifier.fillMaxWidth()) { StepDetail(step, actions) } }
        }
    }
}

private val OUTPUT_KINDS = setOf(StepKind.Command, StepKind.Read, StepKind.List, StepKind.Search)

@Composable
private fun MetaText(step: Step) {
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

private fun hasDetail(step: Step): Boolean = when (val item = step.item) {
    is ChatItem.Thinking -> item.text.isNotBlank()
    is ChatItem.Terminal -> true
    is ChatItem.Tool -> true
    is ChatItem.Diff -> true
    is ChatItem.Approval -> item.decision == null || item.detail.isNotBlank() || item.command.isNotBlank()
    is ChatItem.Question -> true
    else -> true
}

@Composable
private fun StepDetail(step: Step, actions: MessageActions) {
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
private fun CodeSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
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

/** diff：最多 60 行，其余「… 另 N 行」；待确认时行内撤销 / 接受。 */
@Composable
private fun DiffBlock(item: ChatItem.Diff, actions: MessageActions) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var all by remember { mutableStateOf(false) }
    val shown = if (all) item.lines else item.lines.take(60)
    Column(Modifier.fillMaxWidth().chatGlass(HoshinoShapes.small, c.fill, original = Modifier.clip(HoshinoShapes.small).background(c.fill)).padding(vertical = 6.dp)) {
        Text(item.path, style = t.codeSmall, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            shown.forEach { l ->
                val (bg, fg, sign) = when (l.type) {
                    DiffLineType.Add -> Triple(c.success.copy(alpha = 0.12f), c.text, "+")
                    DiffLineType.Remove -> Triple(c.danger.copy(alpha = 0.10f), c.text, "−")
                    DiffLineType.Hunk -> Triple(Color.Transparent, c.accent, "")
                    DiffLineType.Context -> Triple(Color.Transparent, c.text2, " ")
                }
                Row(Modifier.background(bg).padding(horizontal = 10.dp)) {
                    Text((l.newNo ?: l.oldNo)?.toString().orEmpty().padStart(4), style = t.codeSmall, color = c.text3)
                    Spacer(Modifier.width(8.dp))
                    Text("$sign ${l.text}", style = t.codeSmall, color = fg, softWrap = false)
                }
            }
        }
        if (item.lines.size > 60 && !all) DetailLinkPadded("… 另 ${item.lines.size - 60} 行，全部显示") { all = true }
    }
    when (item.state) {
        DiffState.Pending -> Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            HButton("撤销", { actions.onDiff(item.id, false) }, style = BtnStyle.Secondary, compact = true)
            HButton("接受", { actions.onDiff(item.id, true) }, style = BtnStyle.Primary, compact = true)
        }
        DiffState.Accepted -> Unit
        DiffState.Reverted -> Text("已撤销", style = t.footnote, color = c.text3, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun DetailLinkPadded(text: String, onClick: () -> Unit) {
    Box(Modifier.padding(horizontal = 10.dp)) { DetailLink(text, onClick) }
}

/** 内联审批：说明 + 命令 + 「允许一次」（唯一主操作，墨色）+ 其余次按钮。 */
@Composable
internal fun ApprovalInline(item: ChatItem.Approval, onDecide: (String, ApprovalDecision) -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    Column(
        Modifier.fillMaxWidth().then(
            if (HoshinoTheme.ambientGlass) Modifier.chatGlass(
                HoshinoShapes.card, c.warning.copy(alpha = 0.16f), emphasized = item.decision == null,
            ).padding(10.dp) else Modifier
        ),
    ) {
        if (item.title.isNotBlank()) Text(item.title, style = t.caption.copy(fontWeight = FontWeight.Medium), color = c.text)
        if (item.detail.isNotBlank()) Text(item.detail, style = t.caption, color = c.text2, maxLines = if (item.decision == null) 8 else 3, overflow = TextOverflow.Ellipsis)
        if (item.command.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            CodeSurface { Text("$ ${item.command}", style = t.codeSmall, color = c.text, softWrap = false) }
        }
        val d = item.decision
        if (d == null) {
            Spacer(Modifier.height(10.dp))
            val choices = approvalChoices(item.oneShot)
            HButton(ApprovalDecision.AllowOnce.label, { onDecide(item.id, ApprovalDecision.AllowOnce) }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, compact = true)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in choices.filter { it != ApprovalDecision.AllowOnce }) {
                    HButton(choice.label, { onDecide(item.id, choice) }, Modifier.weight(1f), style = if (choice == ApprovalDecision.Deny) BtnStyle.DangerSoft else BtnStyle.Secondary, compact = true)
                }
            }
        }
    }
}

/** 转圈：角度只在 draw 阶段读，不触发重组。 */
@Composable
internal fun StepSpinner(size: Dp, color: Color) {
    val tr = rememberInfiniteTransition(label = "step-spin")
    val angle = tr.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Canvas(Modifier.size(size)) {
        val w = this.size.width * 0.16f
        val inset = w / 2
        val arc = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
        drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w))
        rotate(angle.value) { drawArc(color, -90f, 100f, false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w, cap = StrokeCap.Round)) }
    }
}
