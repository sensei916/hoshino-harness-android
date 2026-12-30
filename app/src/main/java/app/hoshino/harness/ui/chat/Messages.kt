// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.components.ShimmerText
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.markdownText
import app.hoshino.harness.ui.components.plainText
import app.hoshino.harness.ui.components.shareText
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.selection.SelectionContainer
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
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
