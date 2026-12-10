package app.hoshino.harness.preview

import app.hoshino.harness.phone.BallView
import app.hoshino.harness.phone.CapsuleAttachments
import app.hoshino.harness.phone.AspectBox
import app.hoshino.harness.phone.CornerGrips
import app.hoshino.harness.phone.CapsuleSize
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.phone.BallFace
import app.hoshino.harness.phone.OverlayMotion
import app.hoshino.harness.phone.BallGeometry
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assert

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onFirst
import app.hoshino.harness.core.DiffLine
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.ApprovalDecision
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.R
import app.hoshino.harness.ui.tools.TweaksScreen
import app.hoshino.harness.ui.settings.AppearanceScreen
import app.hoshino.harness.ui.AppViewModel
import app.hoshino.harness.ui.phone.VirtualScreenPage
import app.hoshino.harness.phone.MiniChatLog
import app.hoshino.harness.phone.PhoneAccessibilityService
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.ContextUsage
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.FakeHarnessClient
import app.hoshino.harness.core.HarnessClient
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.ToolKind
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.Usage
import app.hoshino.harness.ui.chat.ChatScreen
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.settings.KernelScreen
import app.hoshino.harness.ui.settings.SettingsHomeScreen
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.chat.ModelPickerSheet
import app.hoshino.harness.ui.chat.ReasoningSlider
import dev.hoshino.bridge.KernelStartLevel
import dev.hoshino.bridge.StartupReport
import dev.hoshino.bridge.StartupTimeline
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 预览专用 Application：不拉内核、不启动手机服务，只把 Hoshino 单例指到本地假内核。 */
class PreviewApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Hoshino.applicationContext = applicationContext
        Hoshino.client = PreviewClient()
    }
}

/** 假内核（FakeHarnessClient 的会话/设置），事件流换成可由测试直接推送的脚本，渲染固定的演示对话。 */
class PreviewClient(private val base: FakeHarnessClient = FakeHarnessClient()) : HarnessClient by base {
    val bus = MutableSharedFlow<HarnessEvent>(replay = 512, extraBufferCapacity = 512)
    override val events: SharedFlow<HarnessEvent> get() = bus
}

/**
 * m2.22 前端预览图：在 JVM（Robolectric 原生图形）上渲染真实页面，浅色 + 深色，1080×2400 @420dpi。
 * 只在传入 -Phoshino.previewOut=<目录> 时运行写图；平时作为普通单测跳过输出（仍会渲染一遍，等同冒烟测试）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class UiPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val out: File = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").also { it.mkdirs() }
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        System.setProperty("roborazzi.test.record", "true")
        Hoshino.resetStore()
    }

    private val previewStyle get() = ThemeStyle.parse(System.getProperty("hoshino.previewStyle"))

    private fun theme(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE).edit().putString("theme", if (dark) "Dark" else "Light").putString("motion", "standard").putString("themeStyle", previewStyle.storageKey).commit()
    }

    private fun page(dark: Boolean, content: @Composable () -> Unit) {
        compose.setContent {
            HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light, style = previewStyle) {
                Box(Modifier.fillMaxSize().hoshinoBackdrop()) { content() }
            }
        }
        settle()
    }

    private fun settle(ms: Long = 900) {
        Thread.sleep(ms) // 假内核的连接状态与会话归约跑在 Dispatchers.Default 上
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun shot(name: String, dark: Boolean) {
        compose.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    private val client get() = Hoshino.client as PreviewClient

    private fun demoSessions(): String = runBlocking {
        val titles = listOf("整理相册里的发票照片", "每天 8 点读一遍新闻摘要", "帮我在 12306 查周五的票", "把会议纪要发到工作群", "比较三款降噪耳机")
        titles.reversed().forEach { t -> val s = client.createSession("ws-default", "standard", PermissionTier.WorkspaceWrite); client.renameSession(s.id, t) }
        val s = client.createSession("ws-default", "standard", PermissionTier.WorkspaceWrite)
        client.renameSession(s.id, "明天天气和早上的闹钟")
        s.id
    }

    private fun demoConversation(sid: String) = runBlocking {
        val bus = client.bus
        val t0 = System.currentTimeMillis() - 42_000
        bus.emit(HarnessEvent.TurnStarted(sid, "turn-1", t0, replayed = true))
        bus.emit(HarnessEvent.UserMessage(sid, "u1", "帮我看看明天上海的天气，顺便把早上 7 点的闹钟打开", emptyList<Attachment>()))
        bus.emit(HarnessEvent.ThinkingDelta(sid, "th1", "先查明天上海的天气预报，再打开「时钟」找到 7:00 的闹钟并开启。"))
        bus.emit(HarnessEvent.ThinkingDone(sid, "th1", 2_400))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "tool1", "web_search", "明天 上海 天气", "{\"query\":\"明天 上海 天气\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallOutput(sid, "tool1", "上海 明天：多云转小雨，12–17°C，东北风 3 级，降水概率 60%"))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "tool1", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "tool2", "phone", "打开「时钟」· 开启 07:00 闹钟", "{\"action\":\"tap\",\"target\":\"07:00 闹钟开关\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallOutput(sid, "tool2", "已点击 07:00 闹钟开关，状态：开启"))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "tool2", ToolStatus.Success))
        bus.emit(HarnessEvent.AssistantDelta(sid, "a1", "明天上海**多云转小雨**，12–17°C，下午降水概率 60%，出门记得带伞。\n\n- 07:00 的闹钟已经打开\n- 工作日重复，铃声保持「晨光」\n\n要不要再加一个 6:45 的提前提醒？"))
        bus.emit(HarnessEvent.AssistantDone(sid, "a1"))
        bus.emit(HarnessEvent.UsageReported(sid, "turn-1", Usage(9_800, 820, 5_200, 640, 18_400)))
        bus.emit(HarnessEvent.TurnFinished(sid, "turn-1", cancelled = false, at = t0 + 18_400))
        bus.emit(HarnessEvent.TurnStarted(sid, "turn-2", t0 + 28_000, replayed = true))
        bus.emit(HarnessEvent.UserMessage(sid, "u2", "好的，加一个 6:45 的", emptyList<Attachment>()))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "tool3", "phone", "新建闹钟 06:45 · 工作日", "{\"action\":\"alarm\",\"time\":\"06:45\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "tool3", ToolStatus.Success))
        bus.emit(HarnessEvent.AssistantDelta(sid, "a2", "已添加 **6:45** 的工作日闹钟，备注「提前提醒」。明早会先响 6:45，再响 7:00。"))
        bus.emit(HarnessEvent.AssistantDone(sid, "a2"))
        bus.emit(HarnessEvent.ContextUsageChanged(sid, ContextUsage(usedTokens = 23_500, limitTokens = 128_000, breakdown = listOf("系统提示" to 3_200, "工具定义" to 5_400, "消息" to 11_000, "文件与结果" to 3_900))))
        bus.emit(HarnessEvent.TurnFinished(sid, "turn-2", cancelled = false, at = t0 + 34_000))
    }

    private fun chat(vm: ChatViewModel, dark: Boolean) = page(dark) { ChatScreen(vm = vm, isDark = dark, onToggleTheme = {}, onNavigate = {}) }

    // ---------- 1 对话页空状态 ----------
    @Test fun chatEmptyLight() = chatEmpty(false)
    @Test fun chatEmptyDark() = chatEmpty(true)
    private fun chatEmpty(dark: Boolean) {
        theme(dark); demoSessions()
        val vm = ChatViewModel(); vm.newSession()
        chat(vm, dark); shot("01-chat-empty", dark)
    }

    // ---------- 2 对话页有消息 ----------
    @Test fun chatMessagesLight() = chatMessages(false)
    @Test fun chatMessagesDark() = chatMessages(true)
    private fun chatMessages(dark: Boolean) {
        theme(dark); val sid = demoSessions(); demoConversation(sid)
        Thread.sleep(500)
        val vm = ChatViewModel(); vm.openSession(sid)
        chat(vm, dark)
        shot("02-chat-messages", dark)
        // 展开第一轮折叠的步骤流（「已完成 N 步 · 用时」）。
        val groups = compose.onAllNodesWithText("步 · 用时", substring = true, useUnmergedTree = true)
        val top = groups.fetchSemanticsNodes().withIndex().minByOrNull { it.value.boundsInRoot.top }!!.index
        groups[top].performClick()
        settle(300); shot("02b-chat-steps-expanded", dark)
    }

    /** m2.29 Codex 式步骤流（进行中）：思考、读文件、搜索、命令 + 输出尾部、编辑 + diff、点击/输入、内联审批。 */
    private fun demoSteps(sid: String, at: Long = System.currentTimeMillis() - 83_000, replayed: Boolean = false) = runBlocking {
        val bus = client.bus
        bus.emit(HarnessEvent.TurnStarted(sid, "turn-s", at, replayed = replayed))
        bus.emit(HarnessEvent.UserMessage(sid, "us", "把设置页的「审批后折叠」删掉，跑一下单测，然后在手机上打开蓝牙", emptyList<Attachment>()))
        bus.emit(HarnessEvent.ThinkingDelta(sid, "ths", "**定位设置项**\n\n先搜索「审批后折叠」出现的位置，再改 SettingsScreens.kt，最后跑单测。"))
        bus.emit(HarnessEvent.ThinkingDone(sid, "ths", 3_100))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s1", "bash", "rg 审批后折叠 app/src", "{\"command\":\"rg 审批后折叠 app/src\"}", ToolKind.Bash))
        bus.emit(HarnessEvent.ToolCallOutput(sid, "s1", "app/src/main/java/ui/settings/SettingsScreens.kt:233:  \"审批后折叠\",\n"))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s1", ToolStatus.Success, 0))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s2", "read", "read", "{\"path\":\"app/src/main/java/ui/settings/SettingsScreens.kt\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s2", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s3", "edit", "edit", "{\"path\":\"app/src/main/java/ui/settings/SettingsScreens.kt\"}", ToolKind.Edit))
        bus.emit(HarnessEvent.FileDiff(sid, "d3", "app/src/main/java/ui/settings/SettingsScreens.kt", listOf(
            DiffLine(DiffLineType.Hunk, "@@ -228,9 +228,0 @@", null, null),
            DiffLine(DiffLineType.Remove, "        SectionLabel(\"对话\")", 228, null),
            DiffLine(DiffLineType.Remove, "        GroupCard {", 229, null),
            DiffLine(DiffLineType.Remove, "            ListRow(\"审批后折叠\", …)", 230, null),
            DiffLine(DiffLineType.Add, "        // 审批已内联在步骤流里", null, 228),
        )))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s3", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s4", "bash", "./gradlew :app:testDebugUnitTest", "{\"command\":\"./gradlew :app:testDebugUnitTest\"}", ToolKind.Bash))
        bus.emit(HarnessEvent.ToolCallOutput(sid, "s4", (1..14).joinToString("\n") { "> Task :app:compileDebugKotlin step $it" } + "\nStepModelTest > collapsedTitle PASSED\nStepModelTest > toolVerbs PASSED\nBUILD SUCCESSFUL in 41s"))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s4", ToolStatus.Success, 0))
        bus.emit(HarnessEvent.AssistantDelta(sid, "mid", "单测全过。接下来去手机上打开蓝牙。"))
        bus.emit(HarnessEvent.AssistantDone(sid, "mid"))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s5", "phone_launch_app", "phone_launch_app", "{\"app\":\"设置\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s5", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s6", "phone_tap", "phone_tap", "{\"text\":\"蓝牙\"}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s6", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s7", "phone_screenshot", "phone_screenshot", "{}", ToolKind.Generic))
        bus.emit(HarnessEvent.ToolCallFinished(sid, "s7", ToolStatus.Success))
        bus.emit(HarnessEvent.ToolCallStarted(sid, "s8", "bash", "adb shell svc bluetooth enable", "{\"command\":\"svc bluetooth enable\"}", ToolKind.Bash))
        bus.emit(HarnessEvent.ApprovalRequested(sid, "aps", "执行命令", "通过 Shizuku 打开蓝牙（会改变系统状态）", "svc bluetooth enable"))
    }

    @Test fun chatStepsLiveLight() = chatStepsLive(false)
    @Test fun chatStepsLiveDark() = chatStepsLive(true)
    private fun chatStepsLive(dark: Boolean) {
        theme(dark); val sid = demoSessions(); demoSteps(sid)
        Thread.sleep(500)
        val vm = ChatViewModel(); vm.openSession(sid)
        chat(vm, dark)
        shot("02c-chat-steps-live", dark)
        // 点开命令那一步看输出尾部
        compose.onAllNodesWithText("./gradlew", substring = true, useUnmergedTree = true).onFirst().performClick()
        settle(300); shot("02d-chat-steps-command", dark)
    }

    @Test fun chatStepsDoneLight() = chatStepsDone(false)
    @Test fun chatStepsDoneDark() = chatStepsDone(true)
    private fun chatStepsDone(dark: Boolean) {
        theme(dark)
        val sid = demoSessions()
        val finishedAt = System.currentTimeMillis()
        demoSteps(sid, at = finishedAt - 83_000, replayed = true)
        runBlocking {
            client.bus.emit(HarnessEvent.ApprovalResolved(sid, "aps", ApprovalDecision.AllowOnce))
            client.bus.emit(HarnessEvent.ToolCallOutput(sid, "s8", "Bluetooth enabled"))
            client.bus.emit(HarnessEvent.ToolCallFinished(sid, "s8", ToolStatus.Success, 0))
            client.bus.emit(HarnessEvent.AssistantDelta(sid, "fin", "已完成：\n\n- 删除了设置页的「审批后折叠」（审批现在内联在步骤流里）\n- `:app:testDebugUnitTest` 全部通过\n- 蓝牙已打开"))
            client.bus.emit(HarnessEvent.AssistantDone(sid, "fin"))
            client.bus.emit(HarnessEvent.UsageReported(sid, "turn-s", Usage(18_200, 1_340, 9_000, 880, 83_000)))
            client.bus.emit(HarnessEvent.TurnFinished(sid, "turn-s", cancelled = false, at = finishedAt))
        }
        Thread.sleep(500)
        val vm = ChatViewModel(); vm.openSession(sid)
        chat(vm, dark)
        shot("02e-chat-steps-collapsed", dark)
        compose.onAllNodesWithText("步 · 用时", substring = true, useUnmergedTree = true).onFirst().performClick()
        settle(300)
        compose.onAllNodesWithText("编辑 Settings", substring = true, useUnmergedTree = true).onFirst().performClick()
        settle(300); shot("02f-chat-steps-diff", dark)
    }

    // ---------- 3 侧栏 / 会话列表 ----------
    @Test fun sidebarLight() = sidebar(false)
    @Test fun sidebarDark() = sidebar(true)
    private fun sidebar(dark: Boolean) {
        theme(dark); val sid = demoSessions(); demoConversation(sid)
        Thread.sleep(500)
        val vm = ChatViewModel(); vm.openSession(sid)
        chat(vm, dark)
        compose.onNodeWithContentDescription(app.getString(R.string.cd_sidebar)).performClick()
        settle(300); shot("03-sidebar", dark)
    }

    // ---------- 4 设置主页（品牌卡） ----------
    @Test fun settingsLight() = settings(false)
    @Test fun settingsDark() = settings(true)
    private fun settings(dark: Boolean) {
        theme(dark)
        val vm = compose.runOnUiThread { androidx.lifecycle.ViewModelProvider(compose.activity)[ConfigViewModel::class.java] }
        page(dark) { SettingsHomeScreen(vm, {}, {}) }
        shot("04-settings-home", dark)
    }

    // ---------- 5 设置 → 内核 → 启动与常驻（需要真实 DshHarnessClient；不启动内核，只读一份演示启动报告） ----------
    @Test fun kernelLight() = kernel(false)
    @Test fun kernelDark() = kernel(true)
    private fun kernel(dark: Boolean) {
        theme(dark)
        val start = System.currentTimeMillis() - 60_000
        val tl = StartupTimeline(start, KernelStartLevel.Fast).apply {
            var t = start
            for ((stage, ms) in listOf("rootfs" to 38L, "cleanup" to 12L, "spawned" to 64L, "node" to 210L, "preload" to 180L, "ready" to 520L, "connected" to 46L, "synced" to 90L)) { t += ms; mark(stage, t) }
            compileCache = "on"; outcome = "ready"
        }
        StartupReport.write(File(app.filesDir, "hoshino/runtime"), tl)
        val previous = Hoshino.client
        Hoshino.client = DshHarnessClient(app)
        try {
            val vm = compose.runOnUiThread { androidx.lifecycle.ViewModelProvider(compose.activity)[ConfigViewModel::class.java] }
            page(dark) { KernelScreen(vm, {}) }
            shot("05-kernel-startup", dark)
        } finally { Hoshino.client = previous }
    }

    // ---------- 7 模型选择面板（ModelPickerSheet：推理等级 Segmented + 供应商/模型列表；ModalBottomSheet 是独立窗口，整屏截图） ----------
    @Test fun modelPickerLight() = modelPicker(false)
    @Test fun modelPickerDark() = modelPicker(true)
    @Test fun modelPickerLensLight() = modelPicker(false, lens = true)
    @Test fun modelPickerLensDark() = modelPicker(true, lens = true)
    private fun modelPicker(dark: Boolean, lens: Boolean = false) {
        theme(dark)
        fun m(id: String, name: String, ctx: Int, reasoning: Boolean = true) = ModelInfo(id, name, ctx, 32_000, vision = true, reasoning = reasoning, defaultEffort = ReasoningEffort.Medium)
        val providers = listOf(
            Provider("anthropic", "Anthropic", "anthropic", ProviderProtocol.Anthropic, "https://api.anthropic.com", "sk-***", emptyList(), true,
                listOf(m("claude-sonnet-4-5", "Claude Sonnet 4.5", 200_000), m("claude-haiku-4-5", "Claude Haiku 4.5", 200_000))),
            Provider("deepseek", "DeepSeek", "deepseek", ProviderProtocol.OpenAICompatible, "https://api.deepseek.com", "sk-***", emptyList(), true,
                listOf(m("deepseek-chat", "DeepSeek V3.2", 128_000, reasoning = false), m("deepseek-reasoner", "DeepSeek R1", 128_000))),
        )
        val effort = mutableStateOf(ReasoningEffort.Medium)
        page(dark) {
            ModelPickerSheet(providers, ModelRef("anthropic", "claude-sonnet-4-5"), effort.value,
                {}, { effort.value = it }, {}, {})
        }
        settle(500)
        val palette = if(dark) "dark" else "light"
        if (!lens) {
            captureScreenRoboImage(File(out, "07-model-picker-$palette.png").path)
            return
        }
        val snapshots = System.getProperty("hoshino.previewOut") != null
        val control = compose.onNodeWithContentDescription("推理等级")
        val bounds = control.fetchSemanticsNode().boundsInRoot
        fun render(n: Int, label: String) {
            if (snapshots) captureScreenRoboImage(File(out, "reasoning-$palette-%02d-$label.png".format(n)).path)
        }
        compose.mainClock.autoAdvance = false
        try {
            render(0, "rest")
            control.performTouchInput { down(Offset(width * .337f, height * .47f)) }
            for (i in 1..4) {
                compose.mainClock.advanceTimeBy(48)
                compose.waitForIdle()
                render(i, if (i==4) "pressed" else "expanding")
            }
            for ((j,x) in listOf(.401f,.471f,.537f,.619f).withIndex()) {
                control.performTouchInput { moveTo(Offset(width*x, height*.47f), delayMillis = 48) }
                compose.mainClock.advanceTimeBy(64)
                compose.waitForIdle()
                render(5+j, "drag")
            }
            control.performTouchInput { up() }
            for ((j,ms) in listOf(40L,48L,80L,430L).withIndex()) {
                compose.mainClock.advanceTimeBy(ms)
                compose.waitForIdle()
                render(9+j, if (j==3) "released" else "retracting")
            }
            compose.mainClock.advanceTimeBy(320)
            compose.waitForIdle()
            render(13, "idle")
            compose.runOnIdle { assertEquals(ReasoningEffort.XHigh, effort.value) }
            // The same slider remains the semantically exposed control after release.
            assertEquals(bounds.width, control.fetchSemanticsNode().boundsInRoot.width, .01f)
        } finally { compose.mainClock.autoAdvance = true }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun originalReasoningRetainsKeyboardAndDisabledSemantics() {
        val value = mutableStateOf(ReasoningEffort.Medium)
        val enabled = mutableStateOf(true)
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Light, style = ThemeStyle.Original) {
                Box(Modifier.fillMaxSize()) {
                    ReasoningSlider(value.value, { value.value = it }, enabled = enabled.value)
                }
            }
        }
        compose.waitForIdle()
        val track = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true).onFirst()
        track.performSemanticsAction(SemanticsActions.RequestFocus)
        track.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(ReasoningEffort.High, value.value) }
        track.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertEquals(ReasoningEffort.Medium, value.value); enabled.value = false }
        val passive = compose.onNodeWithContentDescription("推理等级")
        passive.assertIsNotEnabled()
        passive.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
        passive.performTouchInput { down(Offset(width*.76f, height*.46f)); up() }
        compose.runOnIdle { assertEquals(ReasoningEffort.Medium, value.value) }
    }

    @Test fun settingsSwitchLensDark() = settingsSwitchLens(true)
    @Test fun settingsSwitchLensLight() = settingsSwitchLens(false)
    private fun settingsSwitchLens(dark: Boolean) {
        theme(dark)
        val vm = ConfigViewModel()
        page(dark) { SettingsHomeScreen(vm, {}, {}) }
        val label = compose.onNodeWithText("开机与更新后预热")
        label.performScrollTo()
        compose.onRoot().performTouchInput {
            swipe(Offset(width * .48f, height * .83f), Offset(width * .48f, height * .54f), durationMillis = 420L)
        }
        compose.waitForIdle()
        val rowY = label.fetchSemanticsNode().boundsInRoot.center.y
        val toggles = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch), useUnmergedTree = true)
        val i = toggles.fetchSemanticsNodes().withIndex().minByOrNull {
            kotlin.math.abs(it.value.boundsInRoot.center.y - rowY)
        }!!.index
        val node = toggles[i]
        val before = node.fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        val photos = System.getProperty("hoshino.previewOut") != null
        fun frame(n: Int, label: String) {
            if (photos) shot("settings-switch-%02d-$label".format(n),dark)
        }
        compose.mainClock.autoAdvance = false
        try {
            frame(0,"rest-glass")
            node.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(272)
            compose.waitForIdle()
            frame(1,"held")
            val toRight = before == ToggleableState.Off
            node.performTouchInput { moveTo(Offset(width*(if(toRight) .95f else .06f),centerY),delayMillis = 180L) }
            compose.mainClock.advanceTimeBy(168)
            compose.waitForIdle()
            frame(2,"drag")
            node.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(620)
            compose.waitForIdle()
            frame(3,"settled")
            assertTrue("The actual switch toggled once after the optical effect.", node.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] != before)
        } finally { compose.mainClock.autoAdvance = true }
    }

    // ---------- 6 悬浮球迷你对话卡 / 8 悬浮球（View 系统，经反射取 PhoneCapsule.Host 的视图离屏绘制） ----------
    private class Capsule(val hostClass: Class<*>, val host: Any) {
        fun field(name: String): Any? = hostClass.getDeclaredField(name).apply { isAccessible = true }.get(host)
        fun call(name: String) { hostClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(host) }
    }

    private fun capsuleHost(): Capsule {
        val service = Robolectric.buildService(PhoneAccessibilityService::class.java).create().get()
        val hostClass = Class.forName("app.hoshino.harness.phone.PhoneCapsule\$Host")
        val ctor = hostClass.getDeclaredConstructor(PhoneAccessibilityService::class.java).apply { isAccessible = true }
        return Capsule(hostClass, ctor.newInstance(service))
    }

    /** 手机尺寸画布：浅/深灰底示意下层桌面，[place] 把视图放进去；按真机一样 measure/layout/draw 写 PNG。 */
    private fun drawPhone(name: String, dark: Boolean, after: () -> Unit = {}, place: (FrameLayout) -> Unit) {
        val dm = app.resources.displayMetrics
        val frame = FrameLayout(app).apply { setBackgroundColor(if (dark) 0xFF2A2A30.toInt() else 0xFFD9DCE3.toInt()) }
        place(frame)
        frame.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, dm.widthPixels, dm.heightPixels)
        after()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(3, java.util.concurrent.TimeUnit.SECONDS)
        frame.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(bmp))
        File(out, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun detach(v: View) { (v.parent as? android.view.ViewGroup)?.removeView(v) }

    @Test fun capsuleLight() = capsule(false)
    @Test fun capsuleDark() = capsule(true)
    private fun capsule(dark: Boolean) {
        theme(dark)
        val h = chatHost()
        val frame = h.field("cardFrame") as View
        drawCapsule("06-capsule-mini-chat", dark, h, "chat", 360, 500, frame)
    }

    /** m2.26：卡片在舞台里按给定尺寸（dp）摆好；先排一次版拿到真实高度，再按它摆第二次（与真机 onCardLaidOut 一致）。 */
    private fun drawCapsule(name: String, dark: Boolean, h: Capsule, mode: String, wDp: Int, hDp: Int, frame: View, before: () -> Unit = {}) {
        val dm = app.resources.displayMetrics
        val lay = h.hostClass.getDeclaredMethod("layoutForPreview", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
        val w = (wDp * dm.density).toInt(); val ht = (hDp * dm.density).toInt()
        lay.invoke(h.host, mode, w, ht)
        drawPhone(name, dark, after = {
            before()
            Thread.sleep(300)
            lay.invoke(h.host, mode, w, ht)
            (h.field("chatScroll") as android.widget.ScrollView).fullScroll(View.FOCUS_DOWN)
        }) { f -> detach(frame); f.addView(frame, FrameLayout.LayoutParams(-1, -1)) }
    }

    private fun chatHost(): Capsule {
        val sid = "capsule-demo"
        val h = capsuleHost()
        h.hostClass.getDeclaredField("capsuleSid").apply { isAccessible = true }.set(h.host, sid)
        val log = h.field("chatLog") as MiniChatLog
        listOf(
            HarnessEvent.UserMessage(sid, "u1", "打开汽水音乐，静音看 30 条广告领金币", emptyList()),
            HarnessEvent.Notice(sid, "error:1", "请求未完成：连接模型服务失败，重试后仍然不通。请检查网络和 Base URL。"),
            HarnessEvent.UserMessage(sid, "u2", "帮我把微信今天的群文件存到「下载」，只要 PDF", emptyList()),
            HarnessEvent.AssistantDelta(sid, "a2", "好了，季度报告.pdf 已保存到 下载/微信，跳过了 2 张图片。"),
        ).forEach { log.onEvent(it) }
        (h.field("title") as TextView).text = "接着「汽水音乐看广告领金币」"
        h.call("applyChatMode")
        return h
    }

    // m2.26：点 ＋ 后的「照片 / 文件 / 此刻屏幕」+ 已选的两个附件 chip（一张图、一个文件），输入框右侧出现发送键。
    @Test fun capsuleAttachLight() = capsuleAttach(false)
    @Test fun capsuleAttachDark() = capsuleAttach(true)
    private fun capsuleAttach(dark: Boolean) {
        theme(dark)
        val h = chatHost()
        val dir = java.io.File(app.cacheDir, "imports").apply { mkdirs() }
        val id = "00000000-0000-0000-0000-000000000001.jpg"
        java.io.File(dir, id).outputStream().use { demoShot().compress(Bitmap.CompressFormat.JPEG, 80, it) }
        val pending = h.field("pendingFiles") as CapsuleAttachments
        pending.add(listOf(Attachment(id, "IMG_20261201_190412.jpg", AttachmentKind.Image, "84 KB"), Attachment("10000000-0000-0000-0000-000000000002", "2026Q4经营分析.pdf", AttachmentKind.File, "1.2 MB")))
        h.call("renderChips")
        h.hostClass.getDeclaredMethod("attachMenuShown", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(h.host, true)
        (h.field("attachMenu") as View).alpha = 1f
        drawCapsule("06e-capsule-attach", dark, h, "chat", 360, 560, h.field("cardFrame") as View)
    }

    // m2.26：对话卡缩到最小（264×240dp）与拉大（整屏宽 × 640dp）：输入框、按钮不截断，多的高度全给对话区。
    @Test fun capsuleSizesLight() = capsuleSizes(false)
    @Test fun capsuleSizesDark() = capsuleSizes(true)
    private fun capsuleSizes(dark: Boolean) {
        theme(dark)
        val a = chatHost()
        drawCapsule("06f-capsule-chat-min", dark, a, "chat", 264, 240, a.field("cardFrame") as View)
        val b = chatHost()
        drawCapsule("06g-capsule-chat-large", dark, b, "chat", 384, 680, b.field("cardFrame") as View)
    }

    /** 演示画面：一张模拟 App 界面的位图，放进后备 ImageView（与零拷贝 TextureView 同一个圆角容器）。 */
    private fun demoShot(): Bitmap = Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888).also { b ->
        val cv = Canvas(b); val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        cv.drawColor(0xFFEDEDED.toInt())
        p.color = 0xFF07C160.toInt(); cv.drawRect(0f, 0f, 540f, 150f, p)
        for (i in 0 until 9) { p.color = 0xFFFFFFFF.toInt(); cv.drawRect(0f, 170f + i * 112f, 540f, 270f + i * 112f, p); p.color = 0xFFB9C3CF.toInt(); cv.drawRoundRect(24f, 186f + i * 112f, 92f, 254f + i * 112f, 10f, 10f, p); p.color = 0xFF9AA0A6.toInt(); cv.drawRect(112f, 200f + i * 112f, 420f, 220f + i * 112f, p) }
    }

    /** 把卡片摆成「有虚拟屏」的样子（display 在 JVM 上拿不到，按 applyChatMode 的结果手动设）。 */
    private fun screenMode(h: Capsule, takeover: Boolean = false, more: Boolean = false) {
        (h.field("title") as TextView).text = if (takeover) "你在操作 · AI 已暂停" else "正在操作 微信"
        (h.field("elapsed") as TextView).text = "0:42"
        (h.field("current") as TextView).text = "点击「文件传输助手」"
        (h.field("previewArea") as View).visibility = View.VISIBLE
        (h.field("previewArea") as AspectBox).setSource(540, 1200)
        (h.field("chatScroll") as View).visibility = View.GONE
        (h.field("newChatButton") as View).visibility = View.GONE
        (h.field("placeholder") as View).visibility = View.GONE
        (h.field("controls") as View).visibility = View.VISIBLE
        (h.field("takeButton") as View).visibility = View.VISIBLE
        (h.field("statusRow") as View).visibility = View.VISIBLE
        (h.field("moreScroll") as View).visibility = if (more) View.VISIBLE else View.GONE
        if (takeover) {
            h.hostClass.getDeclaredMethod("showTakeover", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(h.host, true)
            (h.field("takeButton") as TextView).text = "交还"
        }
        (h.field("fallbackView") as android.widget.ImageView).apply { visibility = View.VISIBLE; scaleType = android.widget.ImageView.ScaleType.FIT_XY; setImageBitmap(demoShot()) }
    }

    // 有虚拟屏画面时：中间换成画面（按宽高比自适应），外框圆角裁剪；控制行 停止 / 接管 / ⋯。
    @Test fun capsuleScreenLight() = capsuleScreen(false)
    @Test fun capsuleScreenDark() = capsuleScreen(true)
    private fun capsuleScreen(dark: Boolean) {
        theme(dark)
        val h = capsuleHost()
        screenMode(h)
        drawCapsule("06b-capsule-virtual-screen", dark, h, "screen", 288, 640, h.field("cardFrame") as View)
    }

    // m2.26：虚拟屏模式拉宽拉矮（拖右下角中，四角把手显出、拖的那个角高亮）：画面按比例居中，按钮不截断。
    @Test fun capsuleScreenResizedLight() = capsuleScreenResized(false)
    @Test fun capsuleScreenResizedDark() = capsuleScreenResized(true)
    private fun capsuleScreenResized(dark: Boolean) {
        theme(dark)
        val h = capsuleHost()
        screenMode(h)
        val grips = h.field("grips") as CornerGrips
        grips.all = true; grips.active = CapsuleSize.Corner.BottomRight
        drawCapsule("06h-capsule-screen-resized", dark, h, "screen", 380, 420, h.field("cardFrame") as View)
    }

    // 接管中：画面一圈橙色同心描边，输入行换成 返回 / 回车 / 删除 + 输入框。
    @Test fun capsuleTakeoverLight() = capsuleTakeover(false)
    @Test fun capsuleTakeoverDark() = capsuleTakeover(true)
    private fun capsuleTakeover(dark: Boolean) {
        theme(dark)
        val h = capsuleHost()
        screenMode(h, takeover = true)
        drawCapsule("06c-capsule-takeover", dark, h, "screen", 320, 700, h.field("cardFrame") as View)
    }

    // 「更多」展开 + 一条待审批（请你决定区）：卡片自己长高，画面让出高度。
    @Test fun capsuleMoreLight() = capsuleMore(false)
    @Test fun capsuleMoreDark() = capsuleMore(true)
    private fun capsuleMore(dark: Boolean) {
        theme(dark)
        val h = capsuleHost()
        screenMode(h, more = true)
        val decision = h.hostClass.getDeclaredMethod("decision", String::class.java, List::class.java).apply { isAccessible = true }
        decision.invoke(h.host, "运行命令：rm -rf ~/Download/cache", listOf<Pair<String, () -> Unit>>("允许一次" to {}, "本轮允许" to {}, "拒绝" to {}))
        drawCapsule("06d-capsule-more-approval", dark, h, "screen", 300, 600, h.field("cardFrame") as View)
    }

    // m2.26：球 → 卡片形变的三个瞬间（p = 0.15 / 0.5 / 1.02 过冲），球在右侧贴边。只是外形：内容按 p 淡入。
    @Test fun capsuleMorphLight() = capsuleMorph(false)
    @Test fun capsuleMorphDark() = capsuleMorph(true)
    private fun capsuleMorph(dark: Boolean) {
        theme(dark)
        for (p in listOf(0.15f, 0.5f, 1.02f)) {
            val h = chatHost()
            val dm = app.resources.displayMetrics
            val lay = h.hostClass.getDeclaredMethod("layoutForPreview", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
            val w = (360 * dm.density).toInt(); val ht = (500 * dm.density).toInt()
            val morph = h.hostClass.getDeclaredMethod("applyMorph", Float::class.javaPrimitiveType).apply { isAccessible = true }
            val frame = h.field("cardFrame") as View
            lay.invoke(h.host, "chat", w, ht)
            drawPhone("06i-capsule-morph-${(p * 100).toInt()}", dark, after = {
                lay.invoke(h.host, "chat", w, ht)
                h.hostClass.getDeclaredField("morphing").apply { isAccessible = true }.set(h.host, true)
                morph.invoke(h.host, p)
            }) { f -> detach(frame); f.addView(frame, FrameLayout.LayoutParams(-1, -1)) }
        }
    }

    // ---------- 8 悬浮球：右侧贴边吸边半隐藏（60%）+ 左侧贴边带「工作中」小点 + 右侧「需要你」 ----------
    @Test fun ballLight() = ball(false)
    @Test fun ballDark() = ball(true)
    private fun ball(dark: Boolean) {
        theme(dark)
        val a = capsuleHost(); val b = capsuleHost(); val c = capsuleHost()
        val dotA = a.field("dot") as BallView
        val dotB = b.field("dot") as BallView
        val dotC = c.field("dot") as BallView
        a.hostClass.getDeclaredMethod("indicator", Int::class.javaObjectType).apply { isAccessible = true }.invoke(a.host, 0xFF0A84FF.toInt())
        dotA.setLabel("12", BallFace.textSp("12"))
        c.hostClass.getDeclaredMethod("indicator", Int::class.javaObjectType).apply { isAccessible = true }.invoke(c.host, 0xFFFF9F0A.toInt())
        dotC.setLabel("!", 16f)
        dotB.face = OverlayMotion.IDLE_ALPHA
        val dm = app.resources.displayMetrics
        fun px(v: Int) = (v * dm.density + 0.5f).toInt()
        val d = (44 * dm.density).toInt(); val room = (6 * dm.density).toInt(); val m = (4 * dm.density).toInt()
        val win = BallGeometry.windowSize(d, room)
        drawPhone("08-floating-ball", dark) { f ->
            detach(dotA); detach(dotB); detach(dotC)
            f.clipChildren = false
            f.addView(dotB, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(false, dm.widthPixels, d, room, m, true); topMargin = (dm.heightPixels * 0.35f).toInt() })
            f.addView(dotA, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(true, dm.widthPixels, d, room, m, false); topMargin = (dm.heightPixels * 0.55f).toInt() })
            f.addView(dotC, FrameLayout.LayoutParams(win, win).apply { leftMargin = BallGeometry.windowX(false, dm.widthPixels, d, room, m, false); topMargin = (dm.heightPixels * 0.70f).toInt() })
        }
        px(0)
    }

    // ---------- 9 启动图标：真实 adaptive icon（背景网格 + 渐变前景，圆角方形遮罩）与 Android 13 单色主题图标 ----------
    @Test fun launcherIcon() {
        val size = 512
        val icon = app.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        fun save(name: String, draw: (Canvas) -> Unit) {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888); draw(Canvas(bmp))
            File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // 圆角方形（squircle 近似）遮罩：直接画背景 + 前景层，再用圆角矩形裁剪，避免依赖设备的遮罩形状。
        save("09-launcher-icon.png") { cv ->
            val path = android.graphics.Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * 0.225f, size * 0.225f, android.graphics.Path.Direction.CW) }
            cv.clipPath(path)
            val inset = -size / 4 // adaptive 层是 108dp，可见区 72dp：四周各外扩 1/4
            icon.background.setBounds(inset, inset, size - inset, size - inset); icon.background.draw(cv)
            icon.foreground.setBounds(inset, inset, size - inset, size - inset); icon.foreground.draw(cv)
        }
        save("09b-launcher-icon-monochrome.png") { cv ->
            cv.drawColor(0xFF3A3F4A.toInt())
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD6E3FF.toInt() }
            cv.drawCircle(size / 2f, size / 2f, size * 0.45f, paint)
            val mono = icon.monochrome!!.mutate(); mono.setTint(0xFF1B3A6B.toInt())
            val inset = -size / 4 + (size * 0.05f).toInt()
            mono.setBounds(inset, inset, size - inset, size - inset); mono.draw(cv)
        }
    }

    // ---------- 10 分段控件回归：玩机页顶部 Tab + 冻结方式、外观（动效强度） ----------
    @Test fun tweaksLight() = tweaks(false)
    @Test fun tweaksDark() = tweaks(true)
    private fun tweaks(dark: Boolean) {
        theme(dark)
        page(dark) { TweaksScreen({}, {}) }
        shot("10-tweaks-tabs", dark)
        compose.onNodeWithText("系统调节").performClick(); settle(300)
        runCatching { compose.onNodeWithText("冻结方式").performScrollTo() }
        settle(300); shot("10b-tweaks-freeze-mode", dark)
    }

    @Test fun appearanceLight() = appearance(false)
    @Test fun appearanceDark() = appearance(true)
    private fun appearance(dark: Boolean) {
        theme(dark)
        page(dark) { AppearanceScreen(androidx.lifecycle.viewmodel.compose.viewModel<AppViewModel>(), {}) }
        shot("11-settings-appearance", dark)
        if (previewStyle != ThemeStyle.Glass) return
        // Move the thumb along the actual appearance slider, not a standalone optical demo.
        val slider = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress), useUnmergedTree = true)[0]
        compose.mainClock.autoAdvance = false
        try {
            slider.performTouchInput { down(Offset(width * .41f, centerY)); moveTo(Offset(width * .59f, centerY), delayMillis = 70L) }
            compose.mainClock.advanceTimeBy(240)
            compose.waitForIdle()
            shot("11c-settings-thumb-held", dark)
            slider.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            shot("11d-settings-thumb-released", dark)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun appearanceStyleSwitchAndRestore() {
        theme(false)
        val prefs = app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE)
        prefs.edit().putString("themeStyle", "original").putFloat("bodyScale", 1.12f).commit()
        lateinit var state: AppViewModel
        compose.setContent {
            state = androidx.lifecycle.viewmodel.compose.viewModel<AppViewModel>()
            val live = state.prefs.collectAsState().value
            HoshinoTheme(mode = live.themeMode, bodyScale = live.bodyScale, style = live.themeStyle, motion = live.motion) {
                AppearanceScreen(state, {})
            }
        }
        settle(200)
        compose.onNodeWithText(app.getString(R.string.appearance_style_glass)).performClick()
        settle(300)
        assertEquals(ThemeStyle.Glass, state.prefs.value.themeStyle)
        assertEquals(ThemeStyle.Glass, AppViewModel().prefs.value.themeStyle)
        assertEquals(ThemeMode.Light, state.prefs.value.themeMode)
        assertEquals(1.12f, state.prefs.value.bodyScale, .001f)
        shot("11b-selected-glass", false)
        compose.onNodeWithText(app.getString(R.string.appearance_style_original)).performClick()
        settle(300)
        assertEquals(ThemeStyle.Original, state.prefs.value.themeStyle)
        assertEquals(ThemeStyle.Original, AppViewModel().prefs.value.themeStyle)
    }

    @Test fun virtualScreenLight() = virtualScreen(false)
    @Test fun virtualScreenDark() = virtualScreen(true)
    private fun virtualScreen(dark: Boolean) {
        theme(dark)
        page(dark) { VirtualScreenPage({}) }
        shot("12-virtual-screen-page", dark)
    }
}
