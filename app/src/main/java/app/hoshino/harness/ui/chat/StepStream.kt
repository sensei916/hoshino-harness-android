package app.hoshino.harness.ui.chat

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.MarkdownText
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
