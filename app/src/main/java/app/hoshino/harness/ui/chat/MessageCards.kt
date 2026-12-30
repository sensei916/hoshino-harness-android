// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.GoalStatus
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.ThinProgress
import app.hoshino.harness.ui.components.copyToClipboard
import androidx.compose.foundation.text.selection.SelectionContainer
import app.hoshino.harness.ui.components.formatDuration
import app.hoshino.harness.ui.components.formatTokens
import app.hoshino.harness.ui.components.futureTime
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

// ------------------------------------------------------------ Todo / Goal / Schedule

@Composable
internal fun TodoCard(item: ChatItem.Todos) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val done = item.items.count { it.done }
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HIcon(HIcons.ListIcon, size = 16.dp, tint = c.text2)
            Spacer(Modifier.width(8.dp))
            Text(item.title, style = t.bodyMedium, color = c.text, modifier = Modifier.weight(1f))
            Text("$done/${item.items.size}", style = t.codeSmall, color = c.text3)
        }
        Spacer(Modifier.height(8.dp))
        ThinProgress(if (item.items.isEmpty()) 0f else done.toFloat() / item.items.size)
        Spacer(Modifier.height(8.dp))
        item.items.forEach { td ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    td.done -> Box(Modifier.size(16.dp).clip(HoshinoShapes.small).background(c.text), contentAlignment = Alignment.Center) {
                        HIcon(HIcons.Check, size = 12.dp, tint = c.bg)
                    }
                    td.active -> Spinner(16.dp)
                    else -> Box(Modifier.size(16.dp).clip(HoshinoShapes.small).border(1.5.dp, c.text3, HoshinoShapes.small))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    td.text,
                    style = if (td.active) t.bodyMedium else t.body,
                    color = when {
                        td.done -> c.text3
                        td.active -> c.text
                        else -> c.text2
                    },
                    textDecoration = if (td.done) TextDecoration.LineThrough else null,
                )
            }
        }
    }
}

@Composable
internal fun GoalCardView(item: ChatItem.GoalCard, onOpen: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val g = item.goal
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line).clickable(onClick = onOpen).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HIcon(HIcons.Target, size = 16.dp, tint = c.accent)
            Spacer(Modifier.width(8.dp))
            Text("长期目标", style = t.caption, color = c.text3, modifier = Modifier.weight(1f))
            Tag(g.status.label, color = if (g.status == GoalStatus.Active) c.accent else c.text2, bg = if (g.status == GoalStatus.Active) c.accentSoft else c.surface2)
        }
        Spacer(Modifier.height(6.dp))
        Text(g.title, style = t.bodyMedium, color = c.text)
        if (g.description.isNotEmpty()) Text(g.description, style = t.caption, color = c.text2)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ThinProgress(g.progress, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Text("${(g.progress * 100).toInt()}%", style = t.codeSmall, color = c.text3)
        }
    }
}

@Composable
internal fun ScheduleCardView(item: ChatItem.ScheduleCard, onOpen: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val s = item.schedule
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line).clickable(onClick = onOpen).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HIcon(HIcons.Clock, size = 16.dp, tint = c.text2)
            Spacer(Modifier.width(8.dp))
            Text("schedule_create · 定时任务已创建", style = t.caption, color = c.text3, modifier = Modifier.weight(1f))
            Tag(if (s.enabled) "启用" else "暂停", color = if (s.enabled) c.success else c.text2)
        }
        Spacer(Modifier.height(6.dp))
        Text(s.title, style = t.bodyMedium, color = c.text)
        Spacer(Modifier.height(8.dp))
        KeyValue("重复", "${s.repeat.label} · ${s.rule}")
        KeyValue("时区", s.timezone)
        KeyValue("下次运行", futureTime(s.nextRun))
    }
}

@Composable
fun KeyValue(k: String, v: String) {
    val c = HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.width(72.dp))
        Text(v, style = HoshinoTheme.type.caption, color = c.text)
    }
}

// ------------------------------------------------------------ 提示 / 用量

/** m3.4 人话错误诊断卡：一句原因 + 一个自愈按钮 + 折叠的技术详情（可复制）+ 导出本机脱敏诊断。 */
@Composable
internal fun ErrorCard(item: ChatItem.Notice, info: app.hoshino.harness.core.StabilityErrors.Info, actions: MessageActions) {
    val c = HoshinoTheme.colors
    val context = LocalContext.current
    var open by remember(item.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line, HoshinoShapes.card).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(c.danger)
            Spacer(Modifier.width(8.dp))
            Text(info.reason, style = HoshinoTheme.type.body, color = c.text)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (info.action != app.hoshino.harness.core.StabilityErrors.Action.None) actions.onErrorAction?.let { act ->
                HButton(info.action.label, { act(info.action, item) }, style = BtnStyle.Primary, compact = true)
            }
            Text(if (open) "收起技术详情" else "查看技术详情", style = HoshinoTheme.type.caption, color = c.accent, modifier = Modifier.chatActionGlass(emphasized = open).clickable { open = !open }.padding(vertical = 6.dp))
        }
        if (open) {
            SelectionContainer { Text(info.technical, style = HoshinoTheme.type.codeSmall, color = c.text2) }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("复制", style = HoshinoTheme.type.caption, color = c.accent, modifier = Modifier.chatActionGlass().clickable { copyToClipboard(context, info.technical) }.padding(vertical = 4.dp))
                actions.onExportDiagnostics?.let { export -> Text("导出本机诊断报告", style = HoshinoTheme.type.caption, color = c.accent, modifier = Modifier.chatActionGlass().clickable { export() }.padding(vertical = 4.dp)) }
            }
        }
    }
}

@Composable
internal fun NoticeRow(text: String) {
    val c = HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Hairline(Modifier.weight(1f))
        Text(text, style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 10.dp))
        Hairline(Modifier.weight(1f))
    }
}

@Composable
internal fun UsageFooterRow(item: ChatItem.UsageFooter) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val u = item.usage
    Column(Modifier.animateContentSize()) {
        Row(
            Modifier.chatGlass(HoshinoShapes.small, emphasized = expanded, original = Modifier.clip(HoshinoShapes.small)).clickable { expanded = !expanded }
                .padding(vertical = 4.dp, horizontal = if (HoshinoTheme.ambientGlass) 8.dp else 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // m2.29：用时已在步骤流标题里（「已完成 N 步 · 用时」），这里只留用量。
            Text("${formatTokens(u.total)} tokens", style = t.footnote, color = c.text3)
            HIcon(if (expanded) HIcons.ChevronUp else HIcons.ChevronDown, size = 12.dp, tint = c.text3, modifier = Modifier.padding(start = 2.dp))
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 4.dp).widthIn(max = 260.dp).hairlineCard(c.surface, c.line).padding(12.dp)) {
                KeyValue("输入", "%,d".format(u.inputTokens))
                KeyValue("输出", "%,d".format(u.outputTokens))
                KeyValue("缓存读取", "%,d".format(u.cacheReadTokens))
                KeyValue("推理", "%,d".format(u.reasoningTokens))
                KeyValue("耗时", formatDuration(u.durationMs))
            }
        }
    }
}
