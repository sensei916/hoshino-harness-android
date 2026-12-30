package app.hoshino.harness.preview

import android.app.Application
import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.FakeHarnessClient
import app.hoshino.harness.core.HarnessClient
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import com.github.takahirom.roborazzi.captureRoboImage
import app.hoshino.harness.ui.chat.ModelPickerSheet
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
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

    internal val out: File = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").also { it.mkdirs() }
    internal val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        System.setProperty("roborazzi.test.record", "true")
        Hoshino.resetStore()
    }

    internal val previewStyle get() = ThemeStyle.parse(System.getProperty("hoshino.previewStyle"))

    internal fun theme(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE).edit().putString("theme", if (dark) "Dark" else "Light").putString("motion", "standard").putString("themeStyle", previewStyle.storageKey).commit()
    }

    internal fun page(dark: Boolean, style:ThemeStyle = previewStyle, content: @Composable () -> Unit) {
        compose.setContent {
            HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light, style = style) {
                Box(Modifier.fillMaxSize().hoshinoBackdrop()) { content() }
            }
        }
        settle()
    }

    internal fun settle(ms: Long = 900) {
        Thread.sleep(ms) // 假内核的连接状态与会话归约跑在 Dispatchers.Default 上
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    internal fun shot(name: String, dark: Boolean) {
        compose.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    internal val client get() = Hoshino.client as PreviewClient

    // ---------- 1 对话页空状态 ----------
    @Test fun chatEmptyLight() = chatEmpty(false)
    @Test fun chatEmptyDark() = chatEmpty(true)

    // ---------- 2 对话页有消息 ----------
    @Test fun chatMessagesLight() = chatMessages(false)
    @Test fun chatMessagesDark() = chatMessages(true)

    @Test fun chatStepsLiveLight() = chatStepsLive(false)
    @Test fun chatStepsLiveDark() = chatStepsLive(true)

    @Test fun chatStepsDoneLight() = chatStepsDone(false)
    @Test fun chatStepsDoneDark() = chatStepsDone(true)

    // ---------- 3 侧栏 / 会话列表 ----------
    @Test fun sidebarLight() = sidebar(false)
    @Test fun sidebarDark() = sidebar(true)

    // ---------- 4 设置主页（品牌卡） ----------
    @Test fun settingsLight() = settings(false)
    @Test fun settingsDark() = settings(true)

    // ---------- 5 设置 → 内核 → 启动与常驻（需要真实 DshHarnessClient；不启动内核，只读一份演示启动报告） ----------
    @Test fun kernelLight() = kernel(false)
    @Test fun kernelDark() = kernel(true)

    // ---------- 7 模型选择面板（ModelPickerSheet：推理等级 Segmented + 供应商/模型列表；ModalBottomSheet 是独立窗口，整屏截图） ----------
    @Test fun modelPickerLight() = modelPicker(false)
    @Test fun modelPickerDark() = modelPicker(true)
    @Test fun modelPickerLensLight() = modelPicker(false, lens = true)
    @Test fun modelPickerLensDark() = modelPicker(true, lens = true)

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun originalReasoningRetainsKeyboardAndDisabledSemantics() = scenarioOriginalReasoningRetainsKeyboardAndDisabledSemantics()

    @Test fun settingsSwitchLensDark() = settingsSwitchLens(true)
    @Test fun settingsSwitchLensLight() = settingsSwitchLens(false)

    // ---------- 6 悬浮球迷你对话卡 / 8 悬浮球（View 系统，经反射取 PhoneCapsule.Host 的视图离屏绘制） ----------
    internal class Capsule(val hostClass: Class<*>, val host: Any) {
        fun field(name: String): Any? = hostClass.getDeclaredField(name).apply { isAccessible = true }.get(host)
        fun call(name: String) { hostClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(host) }
    }

    @Test fun capsuleLight() = capsule(false)
    @Test fun capsuleDark() = capsule(true)

    // m2.26：点 ＋ 后的「照片 / 文件 / 此刻屏幕」+ 已选的两个附件 chip（一张图、一个文件），输入框右侧出现发送键。
    @Test fun capsuleAttachLight() = capsuleAttach(false)
    @Test fun capsuleAttachDark() = capsuleAttach(true)

    // m2.26：对话卡缩到最小（264×240dp）与拉大（整屏宽 × 640dp）：输入框、按钮不截断，多的高度全给对话区。
    @Test fun capsuleSizesLight() = capsuleSizes(false)
    @Test fun capsuleSizesDark() = capsuleSizes(true)

    // 有虚拟屏画面时：中间换成画面（按宽高比自适应），外框圆角裁剪；控制行 停止 / 接管 / ⋯。
    @Test fun capsuleScreenLight() = capsuleScreen(false)
    @Test fun capsuleScreenDark() = capsuleScreen(true)

    // m2.26：虚拟屏模式拉宽拉矮（拖右下角中，四角把手显出、拖的那个角高亮）：画面按比例居中，按钮不截断。
    @Test fun capsuleScreenResizedLight() = capsuleScreenResized(false)
    @Test fun capsuleScreenResizedDark() = capsuleScreenResized(true)

    // 接管中：画面一圈橙色同心描边，输入行换成 返回 / 回车 / 删除 + 输入框。
    @Test fun capsuleTakeoverLight() = capsuleTakeover(false)
    @Test fun capsuleTakeoverDark() = capsuleTakeover(true)

    // 「更多」展开 + 一条待审批（请你决定区）：卡片自己长高，画面让出高度。
    @Test fun capsuleMoreLight() = capsuleMore(false)
    @Test fun capsuleMoreDark() = capsuleMore(true)

    // m2.26：球 → 卡片形变的三个瞬间（p = 0.15 / 0.5 / 1.02 过冲），球在右侧贴边。只是外形：内容按 p 淡入。
    @Test fun capsuleMorphLight() = capsuleMorph(false)
    @Test fun capsuleMorphDark() = capsuleMorph(true)

    // ---------- 8 悬浮球：右侧贴边吸边半隐藏（60%）+ 左侧贴边带「工作中」小点 + 右侧「需要你」 ----------
    @Test fun ballLight() = ball(false)
    @Test fun ballDark() = ball(true)

    // ---------- 9 启动图标：真实 adaptive icon（背景网格 + 渐变前景，圆角方形遮罩）与 Android 13 单色主题图标 ----------
    @Test fun launcherIcon() = scenarioLauncherIcon()

    // ---------- 10 分段控件回归：玩机页顶部 Tab + 冻结方式、外观（动效强度） ----------
    @Test fun tweaksLight() = tweaks(false)
    @Test fun tweaksDark() = tweaks(true)

    @Test fun appearanceLight() = appearance(false)
    @Test fun appearanceDark() = appearance(true)

    @Test fun appearanceStyleSwitchAndRestore() = scenarioAppearanceStyleSwitchAndRestore()

    @Test fun virtualScreenLight() = virtualScreen(false)
    @Test fun virtualScreenDark() = virtualScreen(true)
}
