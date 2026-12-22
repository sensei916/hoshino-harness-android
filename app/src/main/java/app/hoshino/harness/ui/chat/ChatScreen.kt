package app.hoshino.harness.ui.chat

import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.hoshino.harness.ui.theme.appear
import app.hoshino.harness.ui.theme.containerEnter
import app.hoshino.harness.ui.components.cardSurface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.core.ShizukuStatus
import app.hoshino.harness.core.SystemAccess
import app.hoshino.harness.core.SlashCommand
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoMark
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.Pill
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.components.markdownText
import app.hoshino.harness.ui.components.shareText
import app.hoshino.harness.ui.drawer.SessionAction
import app.hoshino.harness.ui.drawer.Sidebar
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.permission.FullAccessRiskDialog
import app.hoshino.harness.ui.permission.ShizukuGuideSheet
import app.hoshino.harness.ui.permission.TierSheet
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.launch
import app.hoshino.harness.ui.diy.DiySlot

@Composable
fun ChatScreen(
    vm: ChatViewModel,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    val c = HoshinoTheme.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickAttachment=attachmentPicker(vm)
    val drawer = rememberDrawerState(DrawerValue.Closed)

    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    // 会话状态在流式输出时每帧更新：这里只持有 State 对象，不在 ChatScreen 本体里读取它，
    // 否则顶栏、输入框等整屏每帧重组。需要的字段用 derivedStateOf 取出，值不变就不触发重组；消息列表在自己的作用域里读取。
    val feedbackView = LocalView.current
    val sessionState = vm.session.collectAsStateWithLifecycle()
    val running by remember { derivedStateOf { sessionState.value.running } }
    val queued by remember { derivedStateOf { sessionState.value.queued } }
    val contextUsage by remember { derivedStateOf { sessionState.value.contextUsage } }
    val sessionEmpty by remember { derivedStateOf { sessionState.value.turns.isEmpty() } }
    val composer by vm.composer.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val systemAccess by vm.systemAccess.collectAsStateWithLifecycle()
    val slash by vm.slashCommands.collectAsStateWithLifecycle()
    val custom by vm.uiCustomization.collectAsStateWithLifecycle()
    val files by vm.fileSuggestions.collectAsStateWithLifecycle()

    val editingDraft = remember(vm, currentId) { vm.drafts.forSession(currentId) }
    val displayedSessionId = currentId
    var input by editingDraft
    var mentioned by remember(currentId){mutableStateOf<app.hoshino.harness.core.StudioChoice?>(null)}
    val queryingAgent=atQuery(input)!=null || input.text.startsWith("@") || " @" in input.text
    var mentionRows by remember{mutableStateOf(emptyList<app.hoshino.harness.core.StudioChoice>())}
    LaunchedEffect(queryingAgent,connection){mentionRows=if(queryingAgent)runCatching{vm.studioChoices()}.getOrDefault(emptyList()) else emptyList()}
    val liveDraft by vm.liveDraft.collectAsStateWithLifecycle()
    LaunchedEffect(liveDraft,currentId){liveDraft?.let{(target,value)->
        if(target==currentId && input.text.isBlank())input=TextFieldValue(value,TextRange(value.length))
        else vm.toast("没有覆盖现有草稿。请回原会话后重新点卡片。")
        vm.clearLiveDraft()
    }}
    val shared by app.hoshino.harness.core.M2Intents.pending.collectAsStateWithLifecycle()
    LaunchedEffect(shared?.id) {
        shared?.let { task ->
            if (task.newTask) vm.newSession()
            if (task.groupDraft) {
                vm.setTier(app.hoshino.harness.core.PermissionTier.ReadOnly)
                task.suggestedModel?.takeIf { vm.modelInfo(it)!=null }?.let { vm.setModel(it) }
            }
            if (task.text.isNotBlank()) {
                // newSession above changes the destination before this composable is recomposed.
                val target = vm.drafts.forSession(vm.currentId.value)
                val merged = if (target.value.text.isBlank()) task.text else target.value.text + "\n" + task.text
                target.value = TextFieldValue(merged, TextRange(merged.length))
            }
            task.attachment?.let { vm.attach(it) }
            task.notice?.let { vm.toast(it) }
            app.hoshino.harness.core.M2Intents.pending.compareAndSet(task,null)
        }
    }
    // 按住说话：任务在跑时松手就是插话（整句「停止」按停止处理），不在跑时接在输入框后面；拖到改一改总是填进输入框
    val voiceHold=key(currentId) { rememberVoiceHold(onDone={ text, edit ->
        when(val r=dev.hoshino.bridge.voice.VoiceRouting.route(text,input.text,running,edit)){
            is dev.hoshino.bridge.voice.VoiceRouting.Route.Fill->input=TextFieldValue(r.text,androidx.compose.ui.text.TextRange(r.text.length))
            is dev.hoshino.bridge.voice.VoiceRouting.Route.Interject->vm.interject(r.text)
            dev.hoshino.bridge.voice.VoiceRouting.Route.Stop->{vm.stop();vm.toast("已按你说的停止当前任务")}
        }
    },onProblem={vm.toast(it)}) }
    var showTier by remember { mutableStateOf(false) }
    var showRisk by remember { mutableStateOf(false) }
    var showShizuku by remember { mutableStateOf(false) }
    var showModel by remember { mutableStateOf(false) }
    var showContext by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<SessionInfo?>(null) }
    var deleteTargets by remember { mutableStateOf<List<SessionInfo>>(emptyList()) }
    val approval by vm.approval.collectAsStateWithLifecycle()
    val summarizingSessions by app.hoshino.harness.core.Steering.summarizing.collectAsStateWithLifecycle()
    var showApproval by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.exports.collect { e -> runCatching { e.shareFile?.let { f -> app.hoshino.harness.core.AppMedia(ctx).shareFile(f, e.format.mime) } } } }
    var openTask by remember { mutableStateOf<SubTask?>(null) }

    // Kernel/long errors: show the full text (a Toast clips it to "session … is …") with 重试.
    var activeError by remember(vm) { mutableStateOf<Pair<String?, String>?>(null) }
    // m3.4 消息操作的对话框状态
    var editingMessage by remember { mutableStateOf<app.hoshino.harness.core.ChatItem.User?>(null) }
    var deletingRound by remember { mutableStateOf<app.hoshino.harness.core.ChatItem?>(null) }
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

    val tier = (current?.tier ?: composer.tier).takeIf { it in vm.supportedPermissionTiers } ?: PermissionTier.WorkspaceWrite
    val presetName = presets.firstOrNull { it.id == composer.presetId }?.name ?: "Standard"
    val modelInfo = vm.modelInfo(composer.model)
    // m2.32：每个模型都有推理等级（非原生模型走深度思考提示词），胶囊上一律显示当前档。
    val modelLabel = if (modelInfo == null) "选择模型" else if (modelInfo.reasoning || composer.effort!=app.hoshino.harness.core.ReasoningEffort.Off) "${modelInfo.displayName} · ${composer.effort.label}" else modelInfo.displayName

    fun navigate(route: String) {
        scope.launch { drawer.close() }
        onNavigate(route)
    }

    fun pickTier(t: PermissionTier) {
        showTier = false
        if (t == PermissionTier.FullAccess && tier != PermissionTier.FullAccess) {
            if (!app.hoshino.harness.core.ApprovalModeRules.fullAccessNeedsRiskDialog(approval)) {
                if (SystemAccess.authorized(systemAccess)) vm.setTier(PermissionTier.FullAccess) else showShizuku = true
            } else showRisk = true
        } else vm.setTier(t)
    }

    fun sessionAction(s: SessionInfo, a: SessionAction) {
        when (a) {
            SessionAction.Rename -> renameTarget = s
            SessionAction.Fork -> vm.fork(s.id)
            SessionAction.Export -> vm.export(s.id, app.hoshino.harness.core.SessionExportFormat.Markdown)
            SessionAction.ExportJson -> vm.export(s.id, app.hoshino.harness.core.SessionExportFormat.Json)
            SessionAction.ExportReplay -> vm.export(s.id, app.hoshino.harness.core.SessionExportFormat.Replay)
            SessionAction.Pin -> vm.setPinned(s.id, true)
            SessionAction.Unpin -> vm.setPinned(s.id, false)
            SessionAction.Archive -> vm.setArchived(s.id, true)
            SessionAction.Unarchive -> vm.setArchived(s.id, false)
            SessionAction.Delete -> deleteTargets = listOf(s)
        }
    }

    fun runSlash(cmd: SlashCommand) {
        custom.commands.firstOrNull{it.name==cmd.name}?.let{input=TextFieldValue(it.prompt,TextRange(it.prompt.length));return}
        val name = cmd.name
        when (name) {
            "/goal", "/plan", "/schedule" -> input = TextFieldValue("$name ", TextRange(name.length + 1))
            else -> {
                input = TextFieldValue("")
                when (name) {
                    "/permission" -> showTier = true
                    "/export" -> current?.let { vm.export(it.id) } ?: vm.toast("当前没有会话")
                    "/feedback" -> navigate(Routes.FEEDBACK)
                    "/skills" -> navigate(Routes.SKILLS)
                    "/mcp" -> navigate(Routes.MCP)
                    "/compact" -> vm.compact()
                    else -> input = TextFieldValue("$name ", TextRange(name.length + 1))
                }
            }
        }
    }

    LaunchedEffect(currentId) { val sid=currentId ?: return@LaunchedEffect
        vm.watchStudioReview(sid){reference -> if(vm.currentId.value==sid)navigate(Routes.customAiDiff(reference))} }
    fun doSend() {
        // A tap from the outgoing composition must never send its text through the newly opened room.
        if (displayedSessionId != vm.currentId.value || vm.drafts.forSession(displayedSessionId) !== editingDraft) return
        val text = input.text.trim()
        val exact = slash.firstOrNull { it.name == text && it.name !in setOf("/goal", "/plan", "/schedule") }
        if (exact != null) {
            runSlash(exact); return
        }
        if (text.isNotEmpty() || composer.attachments.isNotEmpty()) {
            feedbackView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }
        val used=app.hoshino.harness.core.studioMention(text,mentionRows,mentioned)
        val revision = editingDraft.revision
        vm.send(text, used) { accepted ->
            if (accepted && editingDraft.clearIfUnchanged(revision)) mentioned = null
        }
    }

    // m2.13 横屏 / 平板 / 折叠屏展开：屏宽 ≥ 840dp 时侧栏常驻在左边（菜单键收起 / 展开），内容居中；窄屏照旧抽屉。
    val wideScreen = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= WIDE_SCREEN_DP
    var sidePinned by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    // Key above the drawer/content lambdas: a retained inner Composer can otherwise keep an
    // old editing buffer/callback after A → B → A, despite the root already holding A's draft.
    key(editingDraft) {
    AdaptiveDrawer(
        permanent = wideScreen && sidePinned,
        drawer = drawer,
        sheetColor = c.bg,
        side = {
                DiySlot("sidebar",onNavigate={navigate(it)},onPrompt={input=TextFieldValue(it)}) { Sidebar(
                    customization = custom,
                    onSearchSessions = vm::searchSessions,
                    sessions = sessions,
                    workspaces = workspaces,
                    currentId = currentId,
                    isDark = isDark,
                    onNewSession = { vm.newSession(); scope.launch { drawer.close() } },
                    onOpenSession = { vm.openSession(it); scope.launch { drawer.close() } },
                    onNavigate = { navigate(it) },
                    onSessionAction = { s, a -> sessionAction(s, a) },
                    onDeleteSessions = { deleteTargets = it },
                    onAddWorkspace = { n, p -> vm.addWorkspace(n, p) },
                    onToggleTheme = onToggleTheme,
                )
                }
        },
    ) {
        // m2.21：聊天页浅色下纯白（Mika forChat），侧栏是 #F5F5F7，层次分明。
        Column(
            Modifier.fillMaxSize()
                .then(if (HoshinoTheme.style == app.hoshino.harness.ui.theme.ThemeStyle.Glass) Modifier.hoshinoBackdrop() else Modifier.background(if (c.isDark) c.bg else c.surface))
                .statusBarsPadding(),
        ) {
            // ---------------- 顶栏
            DiySlot("topbar",onNavigate={navigate(it)},onPrompt={input=TextFieldValue(it)}) { Row(
                Modifier.fillMaxWidth().height(56.dp)
                    .then(if (HoshinoTheme.ambientGlass) Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        .chatGlass(HoshinoShapes.card, c.surface) else Modifier)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBtn(HIcons.Menu, stringResource(R.string.cd_sidebar), { if (wideScreen) sidePinned = !sidePinned else scope.launch { drawer.open() } })
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(current?.title ?: stringResource(R.string.new_session), style = HoshinoTheme.type.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ConnectionDot(connection == ConnectionState.Connected, connection == ConnectionState.Connecting)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "${connection.label} · $presetName${if (composer.planMode) stringResource(R.string.plan_suffix) else ""} · ",
                            style = HoshinoTheme.type.caption, color = c.text3, maxLines = 1,
                        )
                        Text(
                            tier.label,
                            style = HoshinoTheme.type.caption,
                            color = if (tier == PermissionTier.FullAccess) c.danger else c.text3,
                            maxLines = 1,
                        )
                    }
                }
                Box {
                    var views by remember { mutableStateOf(false) }
                    IconBtn(HIcons.Phone, stringResource(R.string.screen_views), { views = true })
                    HDropdownMenu(expanded = views, onDismissRequest = { views = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.android_view)) }, onClick = {
                            views = false
                            navigate(Routes.VIRTUAL_SCREEN)
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.mcp_view)) }, onClick = {
                            views = false
                            navigate(Routes.MCP_VIEW)
                        })
                    }
                }
                IconBtn(HIcons.Edit2, stringResource(R.string.new_session), { vm.newSession(); input = TextFieldValue("") })
                Box {
                    var menu by remember { mutableStateOf(false) }
                    IconBtn(HIcons.More, stringResource(R.string.cd_more), { menu = true })
                    HDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val s = current
                        val entries = listOf(
                            MenuEntry("复制整个会话为 Markdown",HIcons.Copy) {app.hoshino.harness.ui.components.copyToClipboard(ctx,sessionState.value.items.joinToString("\n\n"){it.markdownText()})},
                            MenuEntry("截当前屏幕",HIcons.Image) {scope.launch {runCatching{app.hoshino.harness.core.AppSurface.capture()}.onSuccess{app.hoshino.harness.ui.tools.CaptureRequests.selection.value=app.hoshino.harness.ui.tools.CaptureSelection(screen=it);navigate(Routes.SCREENSHOT)}.onFailure{vm.toast(it.message ?: "截图失败")}}},
                            MenuEntry(stringResource(R.string.pdf_menu),HIcons.Image) {app.hoshino.harness.ui.tools.CaptureRequests.selection.value=app.hoshino.harness.ui.tools.CaptureSelection(items=sessionState.value.items.toList(),title=s?.title.orEmpty());navigate(Routes.SCREENSHOT)},
                            MenuEntry(stringResource(R.string.menu_rename), HIcons.Edit) { s?.let { renameTarget = it } },
                            MenuEntry(stringResource(R.string.menu_fork), HIcons.Fork) { s?.let { vm.fork(it.id) } },
                            MenuEntry(stringResource(R.string.menu_export), HIcons.Download) { s?.let { vm.export(it.id) } },
                            MenuEntry("分享回放网页（离线 HTML）", HIcons.Download) { s?.let { vm.export(it.id, app.hoshino.harness.core.SessionExportFormat.Replay) } },
                            MenuEntry(stringResource(R.string.menu_trajectory), HIcons.Layers) { navigate(Routes.TRAJECTORY) },
                            MenuEntry(stringResource(R.string.menu_context), HIcons.Gauge) { showContext = true },
                            MenuEntry(stringResource(R.string.menu_stats), HIcons.Chart) { showStats = true },
                            MenuEntry(stringResource(R.string.menu_archive), HIcons.Archive) { s?.let { vm.setArchived(it.id, true) } },
                            MenuEntry(stringResource(R.string.menu_delete), HIcons.Trash, danger = true) { s?.let { deleteTargets = listOf(it) } },
                        )
                        entries.forEachIndexed { i, e ->
                            if (i == 6) Hairline()
                            val enabled = s != null || i == 4
                            DropdownMenuItem(
                                text = { Text(e.label, style = HoshinoTheme.type.body, color = if (!enabled) c.text3 else if (e.danger) c.danger else c.text) },
                                leadingIcon = { HIcon(e.icon, size = 18.dp, tint = if (e.danger) c.danger else c.text2) },
                                enabled = enabled,
                                onClick = { menu = false; e.onClick() },
                            )
                        }
                    }
                }
            }
            Hairline()

            }
            val composerUi: @Composable (Modifier) -> Unit = { m ->
                DiySlot("input",onNavigate={navigate(it)},onPrompt={input=TextFieldValue(it)}) {
                Composer(
                    value = input,
                    onValueChange = { input = it },
                    state = composer,
                    running = running,
                    queued = queued,
                    presets = presets,
                    tier = tier,
                    modelLabel = modelLabel,
                    contextFraction = contextUsage.fraction,
                    slashCommands = slash,
                    fileSuggestions = files,
                    onFileQuery = { vm.searchFiles(it) },
                    agentSuggestions=mentionRows,onAgentPick={mentioned=it},
                    onSend = { doSend() },
                    onStop = { vm.stop() },
                    onSteer = { vm.steer(it) },
                    onRemoveQueued = { vm.removeQueued(it) },
                    onAddAttachment = pickAttachment,
                    onRemoveAttachment = { vm.removeAttachment(it) },
                    onPickPreset = { vm.setPreset(it) },
                    onTogglePlan = { vm.setPlanMode(it) },
                    onManagePresets = { navigate(Routes.PRESETS) },
                    onOpenTier = { showTier = true },
                    onOpenModel = { showModel = true },
                    onOpenContext = { showContext = true },
                    onSlash = { runSlash(it) },
                    modifier = m,
                    approval = approval,
                    onOpenApproval = { showApproval = true },
                    summarizing = currentId != null && currentId in summarizingSessions,
                    voice = voiceHold,
                    onVoiceProblem = { vm.toast(it) },
                )
                }
            }

            val isHero = currentId == null && sessionEmpty
            Box(Modifier.fillMaxWidth().weight(1f).imePadding()) {
                if (isHero) {
                    Hero(
                        customization = custom,
                        onCustomPrompt = {input=TextFieldValue(it,TextRange(it.length))},
                        workspaces = workspaces.map { it.id to it.name },
                        selectedWorkspace = composer.workspaceId,
                        onSelectWorkspace = { vm.selectWorkspace(it) },
                        onAddWorkspace = { navigate(Routes.CHAT); scope.launch { drawer.open() } },
                        composer = { composerUi(Modifier.fillMaxWidth()) },
                        onChip = { i ->
                            when (i) {
                                0 -> input = TextFieldValue("/plan ", TextRange(6))
                                1 -> input = TextFieldValue("/goal ", TextRange(6))
                                2 -> navigate(Routes.MCP)
                                3 -> navigate(Routes.MODELS)
                            }
                        },
                    )
                } else {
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
                PhonePip(onExpand = { navigate(Routes.VIRTUAL_SCREEN) })
            }
        }
    }

    } // current composer/IME owner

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(
    customization: app.hoshino.harness.core.UiCustomization,
    onCustomPrompt: (String)->Unit,
    workspaces: List<Pair<String, String>>,
    selectedWorkspace: String,
    onSelectWorkspace: (String) -> Unit,
    onAddWorkspace: () -> Unit,
    composer: @Composable () -> Unit,
    onChip: (Int) -> Unit,
) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    // m2.21 空状态（Mika ChatEmptyState + apple.com 首屏）：发光的星标、按时段问候的大标题（Apple Intelligence 式渐变字）、
    // 一句副标题、输入框、四张建议卡依次淡入上移。
    val greeting = remember { heroGreeting(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(40.dp))
        Box(Modifier.size(88.dp).appear(0), contentAlignment = Alignment.Center) {
            // m2.29：去掉呼吸光晕与阴影（不做华丽渐变）：白卡细描边托住标志。
            val markShape = RoundedCornerShape(20.dp)
            Box(
                Modifier.size(68.dp).chatGlass(
                    markShape, c.accent.copy(alpha = 0.20f), emphasized = true,
                    original = Modifier.clip(markShape).background(c.surface).border(androidx.compose.ui.unit.Dp.Hairline, c.edge, markShape),
                ),
                contentAlignment = Alignment.Center,
            ) {
                HoshinoMark(44.dp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            greeting,
            style = HoshinoTheme.type.largeTitle, color = c.text,
            textAlign = TextAlign.Center,
            modifier = Modifier.appear(1).semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(customization.tagline ?: stringResource(R.string.hero_title), style = HoshinoTheme.type.headline.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.text2, textAlign = TextAlign.Center, modifier = Modifier.appear(2))
        Spacer(Modifier.height(18.dp))
        Box(Modifier.appear(3)) {
            var open by remember { mutableStateOf(false) }
            Pill(
                workspaces.firstOrNull { it.first == selectedWorkspace }?.second ?: stringResource(R.string.pick_workspace),
                icon = HIcons.Folder,
                trailing = HIcons.ChevronDown,
                onClick = { open = true },
            )
            HDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                workspaces.forEach { (id, name) ->
                    DropdownMenuItem(
                        text = { Text(name, style = HoshinoTheme.type.body, color = c.text) },
                        leadingIcon = { HIcon(HIcons.Folder, size = 18.dp) },
                        trailingIcon = { if (id == selectedWorkspace) HIcon(HIcons.Check, size = 16.dp, tint = c.accent) },
                        onClick = { open = false; onSelectWorkspace(id) },
                    )
                }
                Hairline()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_workspace_ellipsis), style = HoshinoTheme.type.body, color = c.text) },
                    leadingIcon = { HIcon(HIcons.Plus, size = 18.dp) },
                    onClick = { open = false; onAddWorkspace() },
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Box(Modifier.widthIn(max = 640.dp).appear(4)) { composer() }
        Spacer(Modifier.height(18.dp))
        if (customization.capsules != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.widthIn(max = 640.dp).appear(5),
            ) { customization.capsules.forEach { capsule -> Pill(capsule.label, icon = HIcons.Sparkle, onClick = { onCustomPrompt(capsule.prompt) }) } }
        } else {
            val ideas = listOf(
                Triple(HIcons.ListIcon, stringResource(R.string.chip_plan), "拆步骤、逐项执行"),
                Triple(HIcons.Target, stringResource(R.string.chip_goal), "长期跟踪，自动推进"),
                Triple(HIcons.Server, stringResource(R.string.chip_mcp), "接入外部工具"),
                Triple(HIcons.Cpu, stringResource(R.string.chip_provider), "自带 API Key"),
            )
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ideas.chunked(2).forEachIndexed { r, pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEachIndexed { k, (icon, title, sub) ->
                            val i = r * 2 + k
                            IdeaCard(icon, title.substringBefore(" /"), sub, Modifier.weight(1f).appear(5 + i)) { onChip(i) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

/** 按时段问候（apple.com 式一句大标题）。 */
internal fun heroGreeting(hour: Int): String = when (hour) {
    in 5..10 -> "早上好"
    in 11..13 -> "中午好"
    in 14..17 -> "下午好"
    in 18..22 -> "晚上好"
    else -> "夜深了"
}

/** 建议卡：彩色图标块 + 标题 + 一行说明；按压弹簧缩放。 */
@Composable
private fun IdeaCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, modifier: Modifier, onClick: () -> Unit) {
    val c = HoshinoTheme.colors
    app.hoshino.harness.ui.components.HCard(modifier, onClick = onClick, contentPadding = PaddingValues(14.dp)) {
        app.hoshino.harness.ui.components.IconTile(icon, app.hoshino.harness.ui.components.tileTint(title), size = 32.dp)
        Spacer(Modifier.height(10.dp))
        Text(title, style = HoshinoTheme.type.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, style = HoshinoTheme.type.footnote, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 过程组显示配置（来自 UI 覆盖 DSL）；包成不可变类型，避免 JSONObject/Map 参数让每一行都无法跳过重组。 */
@androidx.compose.runtime.Immutable
data class ProcessDisplay(val display: String = "collapsed", val types: Map<String, Boolean> = emptyMap())

/** 测试钩子：每次某一行实际重组时回调该行 key（生产环境为 null，零开销）。 */
val LocalRecomposeProbe = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** 在自己的重组作用域里读取会话状态：流式更新只重组消息列表，不牵动 ChatScreen 其余部分。 */
@Composable
private fun SessionMessages(session: androidx.compose.runtime.State<app.hoshino.harness.core.SessionState>, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    MessageList(state = session.value, actions = actions, modifier = modifier, sessionId = sessionId)
}

/** 兼容入口：只读视图传入扁平条目。 */
@Composable
fun MessageList(chatItems: List<app.hoshino.harness.core.ChatItem>, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    val state = remember(chatItems) { app.hoshino.harness.core.SessionState.of(chatItems) }
    MessageList(state = state, actions = actions, modifier = modifier, sessionId = sessionId)
}

/**
 * 消息流：reverseLayout 保证流式输出时锚定底部；右侧轮次刻度；回到底部浮钮。
 *
 * 每轮拆成多行（用户消息 / 过程组 / 动作卡 / 回答 / 文件卡 / 用量），每行一个 LazyColumn item，带稳定 key 与 contentType。
 * [TurnPresenter] 按轮次实例缓存：流式更新只重算当前轮，已完成轮次的行对象不变，Compose 直接跳过。
 * 交付文件卡渲染在产生它的那一轮的回答下面（不再常驻列表底部）。
 */
@Composable
fun MessageList(state: app.hoshino.harness.core.SessionState, actions: MessageActions, modifier: Modifier = Modifier, sessionId: String = "") {
    val c = HoshinoTheme.colors
    val listState = key(sessionId) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    val presenter = remember(sessionId) { TurnPresenter() }
    val collapse by ChatDisplayPrefs.collapseApprovals.collectAsStateWithLifecycle()
    val turns = remember(presenter, state.turns, state.deliveries, state.turnMarks, state.running, state.pendingTurn, collapse) { presenter.present(state, collapse) }
    val index = remember(sessionId) { TranscriptIndex() }
    val frame = remember(index, turns) { index.frame(turns) }
    val rows = frame.rows
    val custom by Hoshino.client.uiCustomization.collectAsStateWithLifecycle()
    val processDisplay = remember(custom) {
        val process = custom.raw.optJSONObject("process")
        val types = process?.optJSONObject("types")
        ProcessDisplay(process?.optString("display", "collapsed") ?: "collapsed", types?.keys()?.asSequence()?.associateWith { types.optBoolean(it, false) }.orEmpty())
    }
    val atBottom by remember(listState) { derivedStateOf { !listState.canScrollBackward } }
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val dismissKeyboard = remember(keyboard, ime, density) {
        object : NestedScrollConnection {
            private var downward = 0f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                downward = if (ime.getBottom(density) > 0 && available.y > 0f) downward + available.y else 0f
                if (downward >= with(density) { 28.dp.toPx() }) {
                    keyboard?.hide()
                    downward = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                downward = 0f
                return Velocity.Zero
            }
        }
    }
    // Never animate old history on a delayed replay or when scrolling back to it. Only new rows
    // of the live turn are eligible; the seed/seen set is bounded to that turn, not the transcript.
    val latest = turns.lastOrNull()
    val activeTurnKey = state.turns.lastOrNull()?.key
    val liveEntrance = state.running && !(state.pendingTurn?.replayed ?: state.turnMarks.lastOrNull()?.replayed ?: false)
    val seen = remember(sessionId, activeTurnKey) { latest?.rows?.mapTo(HashSet()) { it.key } ?: HashSet() }

    // m2.22：换会话时整块消息区做一次「容器展开」（graphicsLayer，不重组列表）。
    Box(modifier.then(Modifier.containerEnter(sessionId))) {
        androidx.compose.runtime.CompositionLocalProvider(LocalChatSessionId provides sessionId) {
            LazyColumn(state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize().testTag("direct-transcript").nestedScroll(dismissKeyboard)) {
                item(key = "bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
                items(rows, key = { it.key }, contentType = { it.contentType }) { row ->
                    // m2.21：打开会话时已有的行不动；之后新出现的行（新消息、新卡片）淡入上移一次。只动 graphicsLayer，不重排。
                    val fresh = remember(sessionId, row.key) {
                        liveEntrance && atBottom && row.turnKey == activeTurnKey && row.key !in seen
                    }
                    if (row.turnKey == activeTurnKey) androidx.compose.runtime.SideEffect { seen.add(row.key) }
                    // 宽屏时消息列居中、最宽 820dp（手机竖屏不受影响）。
                    Box(Modifier.fillMaxWidth().then(if (fresh) Modifier.appear(key = row.key, distance = 18.dp) else Modifier), contentAlignment = Alignment.TopCenter) { Box(Modifier.widthIn(max = 820.dp).fillMaxWidth()) { ChatRowView(row, actions, processDisplay) } }
                }
                item(key = "top-spacer", contentType = "spacer") { Spacer(Modifier.height(12.dp)) }
            }
        }

        // Bound composition to the viewport and keep the oldest/newest jump even in very long chats.
        BoxWithConstraints(Modifier.align(Alignment.CenterEnd).padding(end = 2.dp)) {
            val capacity = if (maxHeight.value.isFinite()) {
                ((maxHeight.value + 2f) / 14f).toInt().coerceIn(0, MAX_TURN_JUMPS)
            } else MAX_TURN_JUMPS
            val jumps = remember(frame, capacity) { frame.jumps(capacity) }
            if (jumps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    jumps.forEach { jump ->
                        key(jump.turnNumber) {
                            Box(
                                Modifier.size(width = 20.dp, height = 12.dp)
                                    .chatGlass(HoshinoShapes.pill, c.surface)
                                    .clickable(onClickLabel = "跳到第 ${jump.turnNumber} 轮") {
                                        scope.launch { listState.animateScrollToItem(jump.listIndex) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(width = 10.dp, height = 2.dp).clip(HoshinoShapes.pill).background(c.text3))
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !atBottom,
            enter = fadeIn() + scaleIn(initialScale = 0.6f, animationSpec = app.hoshino.harness.ui.theme.HoshinoMotion.spring<Float>(HoshinoTheme.motion)),
            exit = fadeOut() + scaleOut(targetScale = 0.6f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
        ) {
            Box(
                Modifier.size(40.dp).cardSurface(c, CircleShape)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "回到底部") { scope.launch { listState.animateScrollToItem(0) } },
                contentAlignment = Alignment.Center,
            ) {
                HIcon(HIcons.ArrowDown, size = 18.dp, tint = c.text)
            }
        }
    }
}

@Composable
private fun ChatRowView(row: ChatRow, actions: MessageActions, process: ProcessDisplay) {
    LocalRecomposeProbe.current?.let { probe -> androidx.compose.runtime.SideEffect { probe(row.key) } }
    when (row) {
        is ChatRow.UserRow -> ChatItemView(row.item, actions)
        is ChatRow.ProcessRow -> StepStream(row, actions, process.display)
        is ChatRow.ItemRow -> ChatItemView(row.item, actions)
        is ChatRow.FilesRow -> DeliveredFiles(row.files)
    }
}


/** 屏宽达到这个值（dp）时侧栏常驻：横屏手机、平板、折叠屏展开。 */
const val WIDE_SCREEN_DP = 840

@Composable
private fun AdaptiveDrawer(
    permanent: Boolean,
    drawer: androidx.compose.material3.DrawerState,
    sheetColor: androidx.compose.ui.graphics.Color,
    side: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (permanent) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(320.dp).fillMaxHeight().then(if (HoshinoTheme.ambientGlass) Modifier.hoshinoBackdrop() else Modifier.background(sheetColor))) { side() }
            app.hoshino.harness.ui.components.VHairline()
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    } else ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(
                drawerShape = if (HoshinoTheme.ambientGlass) RoundedCornerShape(topEnd = 26.dp, bottomEnd = 26.dp) else RectangleShape,
                drawerContainerColor = if (HoshinoTheme.ambientGlass) Color.Transparent else sheetColor,
                drawerTonalElevation = 0.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
            ) { side() }
        },
    ) { content() }
}
