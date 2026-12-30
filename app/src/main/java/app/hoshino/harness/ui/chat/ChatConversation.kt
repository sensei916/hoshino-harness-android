package app.hoshino.harness.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.components.shareText
import app.hoshino.harness.ui.nav.Routes
import androidx.compose.runtime.State
import app.hoshino.harness.core.SessionState

@Composable
internal fun ChatPanels.ChatConversation(
    vm: ChatViewModel,
    currentId: String?,
    editingDraft: ConversationDrafts.Field,
    sessionState: State<SessionState>,
    navigate: (String) -> Unit,
    composerUi: @Composable (Modifier) -> Unit,
) {
    val ctx = LocalContext.current
    val feedbackView = LocalView.current
    var input by editingDraft
    Column(Modifier.fillMaxSize()) {
        val messageActions = remember(vm,currentId) {
            MessageActions(
                liveSession=currentId,
                onStudioReview={reference -> navigate(Routes.customAiDiff(reference))},
                onLiveAction={action-> vm.handleLiveAction(action,openOrigin=false,review={navigate(Routes.customAiDiff(it))},draft={ sid,value->
                    if(sid==vm.currentId.value && input.text.isBlank()) input=TextFieldValue(value,TextRange(value.length))
                    else vm.toast("输入栏已有草稿或已切换会话，请先处理后再试。")
                })},
                onApprove = { id, d ->
                    feedbackView.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    vm.respondApproval(id, d)
                },
                onAnswer = { id, a -> vm.answer(id, a) },
                onDiff = { id, a -> vm.resolveDiff(id, a) },
                onOpenSubTask = { openTask = it },
                onOpenGoals = { navigate(Routes.GOALS) },
                onOpenSchedules = { navigate(Routes.SCHEDULES) },
                onScreenshot = {app.hoshino.harness.ui.tools.CaptureRequests.selection.value=app.hoshino.harness.ui.tools.CaptureSelection(items=listOf(it));navigate(Routes.SCREENSHOT)},
                // m2.10 T1：撤回 / 编辑模型还没取走的插话；编辑 = 撤回成功后把原话放回（仍空着的）输入框。
                onWithdrawSteer = { steer -> vm.withdrawSteer(steer.id) },
                onEditSteer = { steer -> vm.withdrawSteer(steer.id) { ok -> if (ok && input.text.isBlank()) input = TextFieldValue(steer.text, TextRange(steer.text.length)) } },
                canEditSteer = { steer -> vm.canEditSteer(input.text, steer) },
                // m3.4 消息操作
                onEditMessage = { u -> editingMessage = u },
                onWithdrawMessage = { u -> vm.withdrawMessage(u.id) { text -> if (text != null && input.text.isBlank()) input = TextFieldValue(text, TextRange(text.length)) } },
                canWithdrawMessage = { u -> app.hoshino.harness.core.MessageOps.isLastRound(sessionState.value.items, u.id) },
                onRegenerate = { item -> vm.regenerate(item.id) },
                onDeleteRound = { item -> deletingRound = item },
                onErrorAction = { action, notice ->
                    when (action) {
                        app.hoshino.harness.core.StabilityErrors.Action.Retry -> vm.regenerate(notice.id)
                        app.hoshino.harness.core.StabilityErrors.Action.Compact -> vm.compactAndRetry(notice.id)
                        app.hoshino.harness.core.StabilityErrors.Action.DropImages -> vm.dropImagesAndRetry(notice.id)
                        app.hoshino.harness.core.StabilityErrors.Action.Settings -> navigate(Routes.MODELS)
                        app.hoshino.harness.core.StabilityErrors.Action.Edit -> app.hoshino.harness.core.MessageOps.roundOf(sessionState.value.items, notice.id)?.let { editingMessage = it.user }
                        app.hoshino.harness.core.StabilityErrors.Action.ExplainReceipt -> vm.explainReceipt(notice.id)
                        app.hoshino.harness.core.StabilityErrors.Action.None -> {}
                    }
                },
                onExportDiagnostics = { vm.exportDiagnostics { report -> shareText(ctx, report) } },
            )
        }
        app.hoshino.harness.ui.phone.PhoneScreenBar(onOpen = { navigate(Routes.VIRTUAL_SCREEN) })
        SessionMessages(
            session = sessionState,
            sessionId = currentId.orEmpty(),
            actions = messageActions,
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        RunSummary(currentId.orEmpty())
        composerUi(Modifier.padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 10.dp).navigationBarsPadding())
    }
}
