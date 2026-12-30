package app.hoshino.harness.ui.chat

import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.core.SystemAccess
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.permission.FullAccessRiskDialog
import app.hoshino.harness.ui.permission.ShizukuGuideSheet
import app.hoshino.harness.ui.permission.TierSheet
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.launch
import androidx.compose.runtime.State
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.core.ContextUsage
import app.hoshino.harness.core.ApprovalState

/** 只在本次聊天界面实例中保留弹层选择。编辑器草稿仍由各自会话持有。 */
@androidx.compose.runtime.Stable
internal class ChatPanels {
    var showTier by mutableStateOf(false)
    var showRisk by mutableStateOf(false)
    var showShizuku by mutableStateOf(false)
    var showModel by mutableStateOf(false)
    var showContext by mutableStateOf(false)
    var showStats by mutableStateOf(false)
    var renameTarget by mutableStateOf<SessionInfo?>(null)
    var deleteTargets by mutableStateOf<List<SessionInfo>>(emptyList())
    var showApproval by mutableStateOf(false)
    var openTask by mutableStateOf<SubTask?>(null)
    // m3.4 消息操作的对话框状态
    var editingMessage by mutableStateOf<app.hoshino.harness.core.ChatItem.User?>(null)
    var deletingRound by mutableStateOf<app.hoshino.harness.core.ChatItem?>(null)
}

@Composable
internal fun ChatPanels.MessageNotices(vm: ChatViewModel, currentId: String?) {
    val ctx = LocalContext.current
    // Kernel/long errors: show the full text (a Toast clips it to "session … is …") with 重试.
    var activeError by remember(vm) { mutableStateOf<Pair<String?, String>?>(null) }
    editingMessage?.let { u ->
        app.hoshino.harness.ui.components.TextInputDialog(title = "编辑后重新生成", initial = u.text, onDismiss = { editingMessage = null },
            onConfirm = { text -> editingMessage = null; vm.editAndResend(u.id, text) }, hint = "这条消息之后的内容会被丢弃，从这里重新生成")
    }
    deletingRound?.let { item ->
        app.hoshino.harness.ui.components.HDialog(title = "删除这一轮对话？", onDismiss = { deletingRound = null }, confirmText = "删除", danger = true,
            onConfirm = { deletingRound = null; vm.deleteRound(item.id) }) {
            Text("这条消息和它的回复会从对话和模型的记忆里去掉；正在运行的会先停止。", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.body)
        }
    }
    LaunchedEffect(vm) { vm.messages.collect { message ->
        if (vm.isFullError(message) || vm.canRetry(message)) activeError = vm.currentId.value to message else toast(ctx, message)
    } }
    activeError?.takeIf { it.first == currentId }?.second?.let { text ->
        if (HoshinoTheme.ambientGlass) HDialog(
            title = "请求未完成", onDismiss = { activeError = null },
            confirmText = "重试", onConfirm = { activeError = null; vm.retryLast(text) },
            confirmEnabled = vm.canRetry(text), dismissText = "关闭",
        ) {
            androidx.compose.foundation.text.selection.SelectionContainer { Text(text, color = HoshinoTheme.colors.text2) }
        } else androidx.compose.material3.AlertDialog(
            onDismissRequest = { activeError = null },
            title = { Text("请求未完成") },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(text) } },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { activeError = null; vm.retryLast(text) }, enabled = vm.canRetry(text)) { Text("重试") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { activeError = null }) { Text("关闭") } },
        )
    }

    val receiptExplanation by vm.receiptExplanation.collectAsStateWithLifecycle()
    receiptExplanation?.let { text ->
        if (HoshinoTheme.ambientGlass) HDialog(
            title = "执行回执说明", onDismiss = vm::closeReceiptExplanation,
            confirmText = "关闭", onConfirm = vm::closeReceiptExplanation, dismissText = "",
        ) {
            androidx.compose.foundation.text.selection.SelectionContainer { Text(text, color = HoshinoTheme.colors.text2) }
        } else androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::closeReceiptExplanation,
            title = { Text("执行回执说明") },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(text) } },
            confirmButton = { androidx.compose.material3.TextButton(onClick = vm::closeReceiptExplanation) { Text("关闭") } },
        )
    }
}

@Composable
internal fun ChatPanels.Sheets(
    vm: ChatViewModel,
    currentId: String?,
    composer: ComposerState,
    tier: PermissionTier,
    approval: ApprovalState,
    contextUsage: ContextUsage,
    sessionState: State<SessionState>,
    navigate: (String) -> Unit,
) {
    val c = HoshinoTheme.colors
    val scope = rememberCoroutineScope()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val systemAccess by vm.systemAccess.collectAsStateWithLifecycle()

    fun pickTier(t: PermissionTier) {
        showTier = false
        if (t == PermissionTier.FullAccess && tier != PermissionTier.FullAccess) {
            if (!app.hoshino.harness.core.ApprovalModeRules.fullAccessNeedsRiskDialog(approval)) {
                if (SystemAccess.authorized(systemAccess)) vm.setTier(PermissionTier.FullAccess) else showShizuku = true
            } else showRisk = true
        } else vm.setTier(t)
    }

    // ---------------- 弹层 / 对话框
    if (showTier) TierSheet(tier, shizuku, onPick = { pickTier(it) }, onDismiss = { showTier = false }, supportedTiers=vm.supportedPermissionTiers, systemAccess = systemAccess)
    if (showRisk) {
        FullAccessRiskDialog(
            onConfirm = {
                showRisk = false
                // m2.8.1: Shizuku 或 内置无线调试助手任一就绪即可；用户仍需在此会话手动确认风险。
                if (SystemAccess.authorized(systemAccess)) vm.setTier(PermissionTier.FullAccess) else showShizuku = true
            },
            onDismiss = { showRisk = false },
        )
    }
    if (showShizuku) {
        ShizukuGuideSheet(
            status = shizuku,
            pendingEnable = true,
            onRefresh = { scope.launch { Hoshino.client.refreshShizuku(); Hoshino.client.refreshSystemAccess() } },
            onRequest = { scope.launch { Hoshino.client.requestShizukuPermission() } },
            onEnable = { vm.setTier(PermissionTier.FullAccess); showShizuku = false },
            onDismiss = { showShizuku = false },
            executionAvailable = PermissionTier.FullAccess in vm.supportedPermissionTiers,
            systemAccess = systemAccess,
            onSetupPhone = { showShizuku = false; navigate(Routes.PHONE_SETUP) },
        )
    }
    if (showModel) {
        ModelPickerSheet(
            providers = providers,
            selected = composer.model,
            effort = composer.effort,
            onPick = { vm.setModel(it) },
            onEffort = { vm.setEffort(it) },
            onAddProvider = { showModel = false; navigate(Routes.MODELS) },
            onDismiss = { showModel = false },
        )
    }
    if (showContext) ContextUsageSheet(contextUsage, onCompact = { vm.compact() }, onDismiss = { showContext = false })
    if (showStats) SessionStatsDialog(sessionState.value.stats, onDismiss = { showStats = false })
    openTask?.let { SubTaskSheet(it, onDismiss = { openTask = null }) }
    renameTarget?.let { s ->
        TextInputDialog(
            title = stringResource(R.string.rename_title),
            initial = s.title,
            onDismiss = { renameTarget = null },
            onConfirm = { vm.rename(s.id, it); renameTarget = null },
        )
    }
    if (deleteTargets.isNotEmpty()) {
        val targets = deleteTargets
        HDialog(
            title = if (targets.size == 1) stringResource(R.string.delete_title) else "删除 ${targets.size} 个会话？",
            onDismiss = { deleteTargets = emptyList() },
            confirmText = "删除",
            danger = true,
            onConfirm = { vm.delete(targets.map { it.id }); deleteTargets = emptyList() },
        ) {
            Text(app.hoshino.harness.ui.drawer.deleteConfirmation(targets, currentId), style = HoshinoTheme.type.body, color = c.text2)
        }
    }
    if (showApproval) {
        ApprovalSheet(
            state = approval,
            hasSession = currentId != null,
            onPick = { mode, scope ->
                showApproval = false
                vm.setApprovalMode(mode, scope)
            },
            onDismiss = { showApproval = false },
        )
    }

}
