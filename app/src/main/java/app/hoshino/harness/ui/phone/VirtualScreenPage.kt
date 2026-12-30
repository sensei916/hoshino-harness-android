package app.hoshino.harness.ui.phone

import app.hoshino.harness.ui.appGlassOnly
import app.hoshino.harness.ui.appChrome
import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoShapes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.core.*
import app.hoshino.harness.phone.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.Demonstration
import app.hoshino.harness.workbench.DEMO_LIMIT_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Full-size in-app screen. Every touch and utterance follows the selected controller. */
@Composable
internal fun VirtualLanePage(controller: PhoneController, lanes: Set<Int>, switchLane: (Int) -> Unit,
    onBack: () -> Unit, onMcpView: (() -> Unit)?) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val takeover = remember(controller) { InAppTakeover.forLane(controller) }
    val scope = rememberCoroutineScope()
    val display by controller.display.collectAsState()
    val liveCanvas by app.hoshino.harness.core.McpPreview.liveSource.collectAsState()
    val wakeProgress by app.hoshino.harness.core.McpPreview.waking.collectAsState()
    val pinnedCanvas by app.hoshino.harness.core.McpPreview.pinned.collectAsState()
    val mcpCanvas = (pinnedCanvas ?: liveCanvas).takeIf { controller.laneId == 1 }
    var showMcpCanvas by remember { mutableStateOf(display == null) }
    val state by controller.state.collectAsState()
    val manual by controller.manual.active.collectAsState()
    val mode by takeover.mode.collectAsState()
    val walkthrough by Demonstration.state.collectAsState()
    val notice by takeover.notice.collectAsState()
    val orientation by controller.orientationMode.collectAsState()
    val resolution by controller.resolution.collectAsState()
    val fps by PhoneDisplayFps.of(context).fps.collectAsState()
    val since by controller.taskSince.collectAsState()
    val handoff by PhoneTakeover.of(context).pending.collectAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    var zoom by remember { mutableStateOf(PreviewZoom.IDENTITY) }
    // m2.9.4: pinch enlarges / shrinks the virtual screen itself (fraction of the space that fits it), not its content.
    val screenPrefs = remember { context.getSharedPreferences("phone_inapp_screen", android.content.Context.MODE_PRIVATE) }
    var screenScale by remember { mutableFloatStateOf(screenPrefs.getFloat("scale", 1f).coerceIn(MIN_SCREEN_SCALE, 1f)) }
    var viewMode by remember { mutableStateOf(false) }
    val doubleTapZoom = false // m2.9.4: double tap goes to the app; pinch resizes the screen
    var debugSteps by remember { mutableStateOf(controller.debugSteps) }
    var showInput by remember { mutableStateOf(false) }
    var showApps by remember { mutableStateOf(false) }
    var recordApp by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showAdapter by remember { mutableStateOf(false) }
    val modelPrefs = remember { PhoneModelPrefs(context) }
    var adapter by remember { mutableStateOf(modelPrefs.mode()) }
    var executor by remember { mutableStateOf(modelPrefs.executor()) }
    var starting by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }

    // While this page is shown the display is not released for idleness; leaving hands back an automatic takeover.
    DisposableEffect(Unit) {
        controller.retainViewer()
        PhoneCapsule.inAppShown()
        onDispose { Demonstration.stopVirtual(); takeover.leaving(); controller.releaseViewer(); PhoneCapsule.inAppHidden() }
    }
    LaunchedEffect(foreground) {
        if (!foreground) { Demonstration.stopVirtual(); takeover.leaving() }
    }
    val activeDemo = walkthrough?.takeIf { it.recording && display?.displayId == it.displayId }
    LaunchedEffect(activeDemo?.started, manual != null) {
        val recording = activeDemo ?: return@LaunchedEffect
        if (manual == null) {
            Demonstration.stopVirtual()
        } else {
            val elapsed = android.os.SystemClock.elapsedRealtime() - recording.started
            delay((DEMO_LIMIT_MS - elapsed).coerceAtLeast(0))
            Demonstration.stopVirtual()
        }
    }
    LaunchedEffect(notice) { notice?.let { toast(context, it); takeover.consumeNotice() } }
    LaunchedEffect(since) { while (since != null) { now = android.os.SystemClock.elapsedRealtime(); delay(1000) } }
    LaunchedEffect(display) { zoom = PreviewZoom.IDENTITY }

    val onMcpCanvas = mcpCanvas != null && showMcpCanvas && handoff == null
    val title = "虚拟屏"
    val subtitle = if (onMcpCanvas) mcpCanvas?.title.orEmpty() else phoneStatusLabel(state, manual != null) + (since?.let { " · " + BallPanelModel.formatElapsed((now - it).coerceAtLeast(0)) } ?: "")
    val stopTask = {
        if (controller.manual.active.value != null) controller.endManualTakeover()
        val sid = controller.state.value.sessionId
        controller.stop(sid, "用户在应用内虚拟屏停止")
        if (sid != null) scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.stop(sid) } }
        toast(context, "已停止")
    }
    val canStop = state.status != PhoneTaskState.Status.Idle || state.sessionId != null
    // m2.25：顶栏只留一个「⋯」（画面设置），其余设置、打开 App、停止都在弹层里；底部一个主操作 + 最少的次操作。
    PageScaffold(title = title, onBack = onBack, subtitle = subtitle, scrollable = false, actions = {
        if (mcpCanvas != null && handoff == null) {
            HButton(if (onMcpCanvas) "Android" else "MCP", { showMcpCanvas = !onMcpCanvas }, compact = true)
        } else if (onMcpView != null) IconBtn(HIcons.Server, "查看 MCP 画面", onMcpView)
        if (canStop) IconBtn(HIcons.Stop, "停止虚拟屏操作", onClick = stopTask)
        IconBtn(HIcons.More, "画面设置", { showMore = true })
    }) {
        wakeProgress.entries.firstOrNull()?.let { (server, progress) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (progress.phase == "sleeping") "正在休眠 $server" else "正在连接 $server", style = t.caption, color = c.text2)
                app.hoshino.harness.ui.chat.LiveElapsedTimer(progress.startedAt, t.caption, c.text2)
            }
        }
        if (onMcpCanvas && foreground && mcpCanvas != null) {
            McpLiveCanvas(mcpCanvas, Modifier.fillMaxWidth().weight(1f).padding(12.dp))
            Spacer(Modifier.navigationBarsPadding())
            return@PageScaffold
        }
        val d = display
        if (d == null) {
            Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                EmptyState("虚拟屏没有在运行", subtitle = "AI 操作手机时会自动打开。也可以现在启动，在里面打开 App 自己看、自己点。", icon = HIcons.Phone)
                HButton(if (starting) "正在启动…" else "启动虚拟屏", {
                    if (starting) return@HButton
                    starting = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) { controller.openViewer() }
                        starting = false
                        if (err != null) toast(context, err)
                    }
                }, style = BtnStyle.Primary, enabled = !starting)
            }
            return@PageScaffold
        }
        // 状态：一行当前步骤；只有需要你时才出现一块提示（不再四行小字堆叠）。
        val step = state.stepsForDisplay(debugSteps).lastOrNull() ?: if (state.status == PhoneTaskState.Status.Idle) "没有任务在跑 · 可以直接在画面上操作" else "等待下一步"
        Text(step, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
        if (activeDemo != null) {
            ListRow(
                "正在录制 ${activeDemo.label}",
                subtitle = "已记下 ${activeDemo.actions.size} 步。结束后可在「演示转技能」查看。",
                trailing = { HButton("结束", Demonstration::stopVirtual, compact = true) },
            )
        }
        val alert = handoff?.let { it.reason.ifBlank { "这一步需要你亲手完成" } + "\n" + if (it.movedToMain) "请在手机主屏操作。完成后回到这里继续。" else "直接在画面上操作，完成后点「处理好了，继续」。" } ?: state.reason?.takeIf { it.isNotBlank() }
        if (alert != null) {
            Text(alert, style = t.caption, color = c.warning,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).appChrome(HoshinoShapes.small, c.warningSoft).padding(horizontal = 12.dp, vertical = 8.dp))
            if (handoff?.acceptsInput == true) HButton("移到手机主屏", {
                PhoneTakeover.of(context).choose(PhoneTakeover.Choice.Take)
            }, modifier = Modifier.padding(horizontal = 16.dp), compact = true, style = BtnStyle.Ghost)
        }
        val shape by d.shape.collectAsState()
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            if (foreground) {
                // The largest size with the display's aspect that fits, times the user's scale.
                val sw = shape.first.coerceAtLeast(1).toFloat(); val sh = shape.second.coerceAtLeast(1).toFloat()
                val fitW = minOf(maxWidth.value, maxHeight.value * sw / sh)
                val fitH = fitW * sh / sw
                VirtualScreenSurface(
                    display = d, zoom = zoom, onZoom = { zoom = it }, laneController = controller,
                    modifier = Modifier.size((fitW * screenScale).dp, (fitH * screenScale).dp)
                        .then(if (c.isDark) Modifier else Modifier.shadow(10.dp, HoshinoShapes.screen, clip = false, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.18f)))
                        .takeoverRing(manual != null || handoff != null),
                    viewMode = viewMode && handoff == null, doubleTapZoom = doubleTapZoom, hiRes = true,
                    onNotice = { toast(context, it) },
                    onResize = { f -> screenScale = (screenScale * f).coerceIn(MIN_SCREEN_SCALE, 1f) },
                    onResizeEnd = { screenPrefs.edit().putFloat("scale", screenScale).apply() },
                )
            }
        }
        // 底部：一个主操作（接管 / 交还）+ 一个次操作；接管中次操作换成返回键和输入，两套高度一致，切换只淡入淡出。
        if (handoff == null && foreground && !viewMode) ScreenVoiceBar(controller, d, lanes, switchLane, stopTask) { op ->
            screenScale = (when (op) { "+" -> screenScale * 1.25f; "-" -> screenScale * .8f; else -> 1f }).coerceIn(MIN_SCREEN_SCALE, 1f)
            screenPrefs.edit().putFloat("scale", screenScale).apply()
        }
        val taking = handoff?.acceptsInput ?: (manual != null)
        VirtualChromeGroup(Modifier.fillMaxWidth().padding(horizontal = 16.dp), HoshinoShapes.pip, verticalInset = 6.dp) {
            Row(
                Modifier.fillMaxWidth().height(64.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HButton("停止", stopTask, style = BtnStyle.DangerSoft, icon = HIcons.Stop, enabled = canStop)
                if (taking) {
                    IconBtn(HIcons.Back, "返回键", { if (takeover.ensure()) scope.launch { if (!controller.userKey(KeyEvent.KEYCODE_BACK)) toast(context, "没有送达虚拟屏") } },
                        modifier = Modifier.appChrome(androidx.compose.foundation.shape.CircleShape, c.fill))
                    IconBtn(HIcons.Edit, "输入文字", { showInput = true }, modifier = Modifier.appChrome(androidx.compose.foundation.shape.CircleShape, c.fill))
                }
                HButton(
                    when { handoff != null -> "处理好了，继续"; manual == null -> "接管"; mode == AutoTakeoverModel.Mode.Auto -> "保持接管"; else -> "交还 AI" },
                    { takeover.button() },
                    modifier = Modifier.weight(1f),
                    style = BtnStyle.Primary,
                )
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }

    if (showMore) {
        HSheet(onDismiss = { showMore = false }, title = "画面设置") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ListRow("显示调试步骤", trailing = { HSwitch(debugSteps, {
                    debugSteps = it
                    controller.debugSteps = it
                }) })
                Segmented(OrientationMode.entries, orientation, { it.label }, { controller.setOrientationMode(it) }, Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("分辨率", style = t.body, color = c.text, modifier = Modifier.width(84.dp))
                    Segmented(listOf(50, 75, 100), resolution, { "$it%" }, controller::setResolution, Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("帧率 $fps", style = t.body, color = c.text, modifier = Modifier.width(84.dp))
                    Box(Modifier.weight(1f)) { HSlider(fps.toFloat(), { PhoneDisplayFps.of(context).set(it.toInt()) }, FpsMath.MIN_FPS.toFloat()..FpsMath.MAX_FPS.toFloat(), FpsMath.SLIDER_STEPS) }
                }
            }
            Spacer(Modifier.height(8.dp))
            GroupCard(Modifier.padding(horizontal = 16.dp)) {
                ListRow("手机操作模型", value = adapter.title, showChevron = true, onClick = {
                    showMore = false
                    showAdapter = true
                })
                Hairline()
                ListRow("查看模式", subtitle = "单指拖动画面，不操作手机", trailing = { HSwitch(viewMode, { viewMode = it }) })
                Hairline()
                ListRow("在虚拟屏打开 App", icon = HIcons.Phone, showChevron = true, onClick = {
                    showMore = false
                    recordApp = false
                    showApps = true
                })
                Hairline()
                ListRow("录制操作演示", icon = HIcons.Layers, showChevron = walkthrough == null, onClick = {
                    showMore = false
                    if (walkthrough != null) {
                        toast(context, "请先到「演示转技能」处理已有演示")
                    } else {
                        recordApp = true
                        showApps = true
                    }
                })
                Hairline()
                ListRow("画面恢复最大", icon = HIcons.Refresh, value = if (screenScale < 0.995f) "${(screenScale * 100).toInt()}%" else "已最大", onClick = {
                    screenScale = 1f; zoom = PreviewZoom.IDENTITY; screenPrefs.edit().putFloat("scale", 1f).apply()
                })
                Hairline()
                ListRow("复制本机计时（不含界面内容）", icon = HIcons.More, onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Hoshino timing",controller.localTiming()))
                    showMore = false
                })
                ListRow("停止任务", icon = HIcons.Stop, titleColor = c.danger, onClick = { showMore = false; stopTask() })
            }
            Text("双指捏合放大 / 缩小虚拟屏本身。点「接管」后 AI 暂停，单指点按、长按、滑动会操作虚拟屏；点「交还 AI」继续。",
                style = t.footnote, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }
    }

    if (showAdapter) HSheet(onDismiss = { showAdapter = false }, title = "手机操作模型") {
        val providers by Hoshino.client.providers.collectAsState()
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            GroupCard {
                PhoneModelMode.entries.forEach { mode ->
                    ListRow(mode.title, subtitle = mode.description, value = if (adapter == mode) "已选择" else "", onClick = {
                        adapter = mode; modelPrefs.setMode(mode)
                    })
                }
            }
            if (adapter == PhoneModelMode.Dual) {
                app.hoshino.harness.ui.components.SectionLabel("选择执行模型")
                val choices = providers.filter { it.enabled }.flatMap { provider -> provider.models.map { provider to it } }
                if (choices.isEmpty()) Text("请先在模型设置配置供应商。", Modifier.padding(16.dp), color = c.text2)
                else GroupCard {
                    choices.forEach { (provider, model) ->
                        val ref = ModelRef(provider.id, model.id)
                        ListRow(model.displayName, subtitle = provider.name, value = if (ref == executor) "已选择" else "", onClick = {
                            modelPrefs.setExecutor(ref); executor = ref
                        })
                    }
                }
            }
        }
    }

    if (showInput) {
        var text by remember { mutableStateOf("") }
        HDialog("输入到虚拟屏", onDismiss = { showInput = false }, confirmText = "发送", confirmEnabled = text.isNotEmpty(), onConfirm = {
            val value = text
            showInput = false
            if (takeover.ensure()) scope.launch { if (!controller.userType(value)) toast(context, "没有送达：先点一下要输入的框") }
        }) {
            Text("先在画面里点中输入框。中文等经剪贴板粘贴，发完立刻还原你的剪贴板；内容不会记录到日志。", style = t.caption, color = c.text3)
            HTextField(text, { text = it }, singleLine = false, minLines = 2, placeholder = "要输入的文字")
        }
    }
    if (showApps) {
        var apps by remember { mutableStateOf<List<PhoneApps.App>>(emptyList()) }
        var query by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { controller.launcherApps() } }
        HSheet(onDismiss = { showApps = false }, title = if (recordApp) "选择要演示的 App" else "在虚拟屏打开 App") {
            HTextField(query, { query = it }, Modifier.padding(horizontal = 16.dp), placeholder = "搜索", leading = HIcons.Search)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(apps.filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }, key = { it.packageName }) { app ->
                    Text(app.label, style = t.body, color = c.text, modifier = Modifier.fillMaxWidth().appGlassOnly(HoshinoShapes.small, c.surface).clickable {
                        showApps = false
                        if (recordApp && takeover.mode.value != AutoTakeoverModel.Mode.Sticky) takeover.button()
                        if (takeover.ensure()) scope.launch {
                            if (!controller.userLaunch(app.packageName)) {
                                toast(context, "没能在虚拟屏打开 ${app.label}（它可能正开在主屏上）")
                            } else if (recordApp) {
                                val displayId = controller.agentDisplayId()
                                if (displayId == null || !Demonstration.start(app.packageName, app.label, displayId)) {
                                    toast(context, "未能开始录制，请检查「演示转技能」里的记录")
                                }
                            }
                        }
                    }.padding(horizontal = 20.dp, vertical = 13.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private const val MIN_SCREEN_SCALE = 0.25f
