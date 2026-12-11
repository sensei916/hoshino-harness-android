// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.approvalChoices
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.GoalStatus
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.components.ShimmerText
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.ThinProgress
import app.hoshino.harness.ui.components.VHairline
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.markdownText
import app.hoshino.harness.ui.components.plainText
import app.hoshino.harness.ui.components.shareText
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.selection.SelectionContainer
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import app.hoshino.harness.ui.components.formatDuration
import app.hoshino.harness.ui.components.formatTokens
import app.hoshino.harness.ui.components.futureTime
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/** 消息项回调集合 */
data class MessageActions(
    val onApprove: (String, ApprovalDecision) -> Unit = { _, _ -> },
    val onAnswer: (String, String) -> Unit = { _, _ -> },
    val onDiff: (String, Boolean) -> Unit = { _, _ -> },
    val onOpenSubTask: (SubTask) -> Unit = {},
    val onOpenGoals: () -> Unit = {},
    val onOpenSchedules: () -> Unit = {},
    val onScreenshot: ((ChatItem) -> Unit)? = null,
    /** 撤回一句模型还没取走的插话（m2.10 T1）；null = 不提供。 */
    val onWithdrawSteer: ((ChatItem.User) -> Unit)? = null,
    /** 编辑插话 = 撤回后把原话放回输入框；[canEditSteer] 为 false（输入框已有草稿等）时不提供。 */
    val onEditSteer: ((ChatItem.User) -> Unit)? = null,
    val canEditSteer: (ChatItem.User) -> Boolean = { false },
    // m3.4 消息操作（长按菜单）：null = 不提供。
    val onEditMessage: ((ChatItem.User) -> Unit)? = null,
    val onWithdrawMessage: ((ChatItem.User) -> Unit)? = null,
    val canWithdrawMessage: (ChatItem.User) -> Boolean = { false },
    val onRegenerate: ((ChatItem) -> Unit)? = null,
    val onDeleteRound: ((ChatItem) -> Unit)? = null,
    /** m3.4 人话错误卡的一键自愈与诊断导出。 */
    val onErrorAction: ((app.hoshino.harness.core.StabilityErrors.Action, ChatItem.Notice) -> Unit)? = null,
    val onExportDiagnostics: (() -> Unit)? = null,
    val liveSession:String?=null,
    val onLiveAction:((app.hoshino.harness.core.LiveSurfaceAction)->Unit)?=null,
    val onStudioReview:((String)->Unit)?=null,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatItemView(item: ChatItem, actions: MessageActions, modifier: Modifier = Modifier) {
    var menu by remember(item.id) { mutableStateOf(false) }
    var frozen by remember(item.id) { mutableStateOf<ChatItem?>(null) }
    val context=LocalContext.current
    val rendered=frozen ?: item
    Box(modifier.fillMaxWidth().combinedClickable(onClick={},onLongClick={menu=true}).padding(horizontal = 16.dp, vertical = 6.dp)) {
        @Composable fun MessageContent() { when (val item=rendered) {
            is ChatItem.User -> UserBubble(item)
            // m2.29：思考 / 工具 / 命令 / 改文件 / 审批 / 提问 统一为步骤行（与一轮里的步骤流同一套样式）。
            is ChatItem.Tool -> when {
                item.name=="render_interactive_ui" && item.status == ToolStatus.Success &&
                    !actions.liveSession.isNullOrBlank() && item.callId!=null && actions.onLiveAction!=null ->
                    app.hoshino.harness.ui.iui.IntelligentUiRenderer(actions.liveSession,item.callId,actions.onLiveAction,item.output.take(4000))
                item.name=="custom_ai_propose_patch" && item.status==ToolStatus.Success && actions.onStudioReview!=null -> {
                    val reference=remember(item.output){app.hoshino.harness.core.studioProposalReference(item.output)}
                    if(reference!=null) androidx.compose.material3.TextButton(onClick={actions.onStudioReview.invoke(reference)}) {
                        Text("审阅智能体修改建议",color=HoshinoTheme.colors.accent)
                    } else StandaloneStep(item,actions)
                }
                else -> StandaloneStep(item, actions)
            }
            is ChatItem.Thinking, is ChatItem.Terminal, is ChatItem.Diff, is ChatItem.Approval, is ChatItem.Question -> StandaloneStep(item, actions)
            is ChatItem.Assistant -> AssistantMessage(item)
            is ChatItem.Subagents -> SubagentCard(item, actions.onOpenSubTask)
            is ChatItem.Todos -> TodoCard(item)
            is ChatItem.GoalCard -> GoalCardView(item, actions.onOpenGoals)
            is ChatItem.ScheduleCard -> ScheduleCardView(item, actions.onOpenSchedules)
            is ChatItem.Notice -> app.hoshino.harness.core.StabilityErrors.parse(item.text)?.let { info -> ErrorCard(item, info, actions) } ?: NoticeRow(item.text)
            is ChatItem.UsageFooter -> UsageFooterRow(item)
        } }
        Column {
            if(frozen!=null) {
                Text("完成选择",color=HoshinoTheme.colors.accent,style=HoshinoTheme.type.caption,modifier=Modifier.chatActionGlass(emphasized = true).clickable { frozen=null }.then(
                    if (HoshinoTheme.ambientGlass) Modifier.padding(horizontal = 8.dp, vertical = 4.dp) else Modifier.padding(bottom=8.dp)
                ))
                // Freeze this item's display, while the real event stream keeps accumulating.
                SelectionContainer { MessageContent() }
            } else app.hoshino.harness.ui.diy.DiySlot(when(item){is ChatItem.Tool->"tool";is ChatItem.Terminal->"terminal";is ChatItem.Thinking->"thinking";else->"message"}){MessageContent()}
        }
        HDropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
            // 已发出、模型还没取走的插话：撤回 / 编辑（打开菜单时读一次状态；真正能否撤回由内核裁决）。
            val steer=(item as? ChatItem.User)?.takeIf { menu && it.steer && app.hoshino.harness.core.Steering.states.value[it.id]?.withdrawable==true }
            if(steer!=null) {
                actions.onWithdrawSteer?.let { withdraw -> DropdownMenuItem(text={Text("撤回")},onClick={menu=false;withdraw(steer)}) }
                actions.onEditSteer?.takeIf { actions.canEditSteer(steer) }?.let { edit -> DropdownMenuItem(text={Text("编辑")},onClick={menu=false;edit(steer)}) }
            }
            // m3.4：已发出的用户消息 → 编辑 / 撤回 / 删除；AI 回复 → 重新生成 / 删除（截断后历史不留孤儿 tool_call）。
            val sent=(item as? ChatItem.User)?.takeIf { !it.steer && app.hoshino.harness.core.MessageOps.seqOf(it.id)!=null }
            if(sent!=null) {
                actions.onEditMessage?.let { edit -> DropdownMenuItem(text={Text("编辑后重新生成")},onClick={menu=false;edit(sent)}) }
                actions.onWithdrawMessage?.takeIf { actions.canWithdrawMessage(sent) }?.let { w -> DropdownMenuItem(text={Text("撤回")},onClick={menu=false;w(sent)}) }
            }
            if(item is ChatItem.Assistant) actions.onRegenerate?.let { r -> DropdownMenuItem(text={Text("重新生成")},onClick={menu=false;r(item)}) }
            if(sent!=null || item is ChatItem.Assistant) actions.onDeleteRound?.let { d -> DropdownMenuItem(text={Text("删除这一轮",color=HoshinoTheme.colors.danger)},onClick={menu=false;d(item)}) }
            DropdownMenuItem(text={Text("复制全文")},onClick={menu=false;copyToClipboard(context,item.plainText())})
            DropdownMenuItem(text={Text("复制为 Markdown")},onClick={menu=false;copyToClipboard(context,item.markdownText())})
            DropdownMenuItem(text={Text("选择文本")},onClick={menu=false;frozen=item})
            DropdownMenuItem(text={Text("分享")},onClick={menu=false;shareText(context,item.markdownText())})
            DropdownMenuItem(text={Text(if(actions.onScreenshot==null)"截图 · 即将支持" else "截图")},enabled=actions.onScreenshot!=null,onClick={menu=false;actions.onScreenshot?.invoke(item)})
        }
    }
}

// ------------------------------------------------------------ 用户

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserBubble(item: ChatItem.User) {
    val c = HoshinoTheme.colors
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (item.steer) {
            Text("插话", style = HoshinoTheme.type.footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.accent, modifier = Modifier.padding(bottom = 4.dp, end = 6.dp))
        }
        if (item.attachments.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item.attachments.forEach { a -> AttachmentThumb(a.name, a.kind, a.sizeLabel) }
            }
            Spacer(Modifier.height(6.dp))
        }
        if (item.text.isNotEmpty()) {
            Text(
                item.text,
                // m2.29：用户气泡 = 浅灰实色（fill）+ 正文墨色，蓝色只作点缀；插话用淡强调底区分。
                style = HoshinoTheme.type.body,
                color = c.text,
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .chatGlass(
                        HoshinoShapes.userBubble, c.accent.copy(alpha = if (item.steer) 0.43f else 0.20f),
                        emphasized = item.steer,
                        original = Modifier.clip(HoshinoShapes.userBubble).background(if (item.steer) c.accentSoft else c.fill),
                    )
                    .padding(horizontal = 15.dp, vertical = 10.dp),
            )
        }
        if (item.steer) SteerStatusLine(item.id)
    }
}

@Composable
fun AttachmentThumb(name: String, kind: AttachmentKind, size: String, onRemove: (() -> Unit)? = null) {
    val c = HoshinoTheme.colors
    Row(
        Modifier.hairlineCard(c.surface, c.line, HoshinoShapes.small).padding(start = 6.dp, end = if (onRemove != null) 2.dp else 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).chatGlass(HoshinoShapes.small, c.accent.copy(alpha = 0.18f), original = Modifier.clip(HoshinoShapes.small).background(c.surface2)), contentAlignment = Alignment.Center) {
            HIcon(
                when (kind) {
                    AttachmentKind.Image, AttachmentKind.Camera -> HIcons.Image
                    AttachmentKind.WorkspaceFile -> HIcons.At
                    AttachmentKind.File -> HIcons.File
                },
                size = 16.dp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(name, style = HoshinoTheme.type.caption, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
            if (size.isNotEmpty()) Text(size, style = HoshinoTheme.type.codeSmall, color = c.text3)
        }
        if (onRemove != null) {
            Box(Modifier.size(28.dp).chatGlass(CircleShape, original = Modifier.clip(CircleShape)).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
                HIcon(HIcons.Close, size = 14.dp, tint = c.text3)
            }
        }
    }
}

// ------------------------------------------------------------ 助手

@Composable
private fun AssistantMessage(item: ChatItem.Assistant) {
    if (item.streaming && item.content.isBlankText()) {
        ShimmerText("正在生成…", HoshinoTheme.type.body)
    } else {
        val c = HoshinoTheme.colors
        if (HoshinoTheme.ambientGlass) {
            Box(Modifier.fillMaxWidth().chatGlass(HoshinoShapes.card, c.surface).padding(horizontal = 12.dp, vertical = 8.dp)) {
                MarkdownText(item.content, Modifier.fillMaxWidth())
            }
        } else MarkdownText(item.content, Modifier.fillMaxWidth())
    }
}

// ------------------------------------------------------------ 工具调用

/** 转圈（角度在 draw 阶段读，见 [StepSpinner]）。 */
@Composable
fun Spinner(size: Dp, color: Color = HoshinoTheme.colors.accent) = StepSpinner(size, color)

/** 当前消息列表所属会话（「查看完整输出」按需从会话日志读取时使用）。 */
val LocalChatSessionId = androidx.compose.runtime.staticCompositionLocalOf { "" }

@Composable
internal fun TruncatedNote(text: String, callId: String?) {
    val c = HoshinoTheme.colors
    val sessionId = LocalChatSessionId.current
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.weight(1f))
        if (callId != null && sessionId.isNotBlank()) HButton("查看完整输出", { open = true }, compact = true)
    }
    if (open && callId != null) FullOutputSheet(sessionId, callId) { open = false }
}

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
private fun ErrorCard(item: ChatItem.Notice, info: app.hoshino.harness.core.StabilityErrors.Info, actions: MessageActions) {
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
private fun NoticeRow(text: String) {
    val c = HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Hairline(Modifier.weight(1f))
        Text(text, style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 10.dp))
        Hairline(Modifier.weight(1f))
    }
}

@Composable
private fun UsageFooterRow(item: ChatItem.UsageFooter) {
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
