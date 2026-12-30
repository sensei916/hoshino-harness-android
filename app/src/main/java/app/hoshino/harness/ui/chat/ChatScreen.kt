@file:JvmName("ChatScreenKt")
@file:JvmMultifileClass

package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.core.SlashCommand
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.drawer.SessionAction
import app.hoshino.harness.ui.drawer.Sidebar
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import kotlinx.coroutines.launch
import app.hoshino.harness.ui.diy.DiySlot

@Composable
fun ChatScreen(
    vm: ChatViewModel,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onNavigate: (String) -> Unit,
) {
    val panels = remember { ChatPanels() }
    panels.ChatWorkspace(vm, isDark, onToggleTheme, onNavigate)
}

@Composable
private fun ChatPanels.ChatWorkspace(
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
    val connection by vm.connection.collectAsStateWithLifecycle()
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
    val approval by vm.approval.collectAsStateWithLifecycle()
    val summarizingSessions by app.hoshino.harness.core.Steering.summarizing.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.exports.collect { e -> runCatching { e.shareFile?.let { f -> app.hoshino.harness.core.AppMedia(ctx).shareFile(f, e.format.mime) } } } }
    MessageNotices(vm, currentId)

    val tier = (current?.tier ?: composer.tier).takeIf { it in vm.supportedPermissionTiers } ?: PermissionTier.WorkspaceWrite
    val presetName = presets.firstOrNull { it.id == composer.presetId }?.name ?: "Standard"
    val modelInfo = vm.modelInfo(composer.model)
    // m2.32：每个模型都有推理等级（非原生模型走深度思考提示词），胶囊上一律显示当前档。
    val modelLabel = if (modelInfo == null) "选择模型" else if (modelInfo.reasoning || composer.effort!=app.hoshino.harness.core.ReasoningEffort.Off) "${modelInfo.displayName} · ${composer.effort.label}" else modelInfo.displayName

    fun navigate(route: String) {
        scope.launch { drawer.close() }
        onNavigate(route)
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
    val enoughWidth=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= WIDE_SCREEN_DP
    var sidePinned by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    // Key above the drawer/content lambdas: a retained inner Composer can otherwise keep an
    // old editing buffer/callback after A → B → A, despite the root already holding A's draft.
    app.hoshino.harness.ui.workbench.ChatWorkstation(vm,sessionState,currentId.orEmpty(),current?.title ?: "新会话",
        connection==app.hoshino.harness.core.ConnectionState.Connected,running,::navigate) { embedded ->
    val wideScreen=enoughWidth && !embedded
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
                ChatHeader(
                    vm, currentId, current, composer, connection, editingDraft, sessionState,
                    presetName, tier, ::navigate,
                ) {
                    if (wideScreen) sidePinned = !sidePinned else scope.launch { drawer.open() }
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
                        ChatConversation(vm, currentId, editingDraft, sessionState, ::navigate, composerUi)
                    }
                    if(!embedded) PhonePip(onExpand = { navigate(Routes.VIRTUAL_SCREEN) })
                }
            }
        }
    } // current composer/IME owner
    }

    Sheets(vm, currentId, composer, tier, approval, contextUsage, sessionState, ::navigate)
}
