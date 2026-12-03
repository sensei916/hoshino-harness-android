package app.hoshino.harness.preview

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SubStep
import app.hoshino.harness.core.SubTask
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.chat.MessageActions
import app.hoshino.harness.ui.chat.ReasoningSlider
import app.hoshino.harness.ui.chat.StepLine
import app.hoshino.harness.ui.chat.StepRules
import app.hoshino.harness.ui.chat.StreamEntry
import app.hoshino.harness.ui.chat.reasoningRing
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * m2.32 推理等级滑块与 Ultra 预览：各档滑块、Max 流光静帧、Ultra 进入特效静帧与静止态、发送键细环、Ultra 子代理步骤组（浅 / 深色）。
 * -Phoshino.previewOut=<目录> 时写图，平时等同冒烟测试。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class ReasoningPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out: File = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").also { it.mkdirs() }
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() { System.setProperty("roborazzi.test.record", "true") }
    private fun theme(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE).edit().putString("theme", if (dark) "Dark" else "Light").putString("motion", "standard").commit()
    }
    private fun shot(name: String, dark: Boolean) = compose.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)

    /** 模型面板顶部的样子：标题 + 滑块 + 一个示意的模型行。 */
    @Composable
    private fun Sheet(level: ReasoningEffort, native: Boolean = true, protocol: ProviderProtocol = ProviderProtocol.OpenAICompatible, levels: List<String> = emptyList(), onChange: (ReasoningEffort) -> Unit = {}) {
        val c = HoshinoTheme.colors
        Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
            Text("模型", style = HoshinoTheme.type.title, color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(14.dp))
            Text("推理等级", style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(6.dp))
            ReasoningSlider(level, onChange, Modifier.fillMaxWidth().padding(horizontal = 20.dp), native = native, protocol = protocol, levels = levels)
            Spacer(Modifier.height(18.dp))
            // 输入栏右下角：发送键（Max 蓝细环 / Ultra 彩色细环）
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                Text("发送键：", style = HoshinoTheme.type.footnote, color = c.text3)
                Box(Modifier.size(40.dp).reasoningRing(level, c.accent).padding(2.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                    HIcon(HIcons.ArrowUp, size = 18.dp, tint = c.onAccent)
                }
            }
        }
    }

    private fun page(dark: Boolean, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light) { Box(Modifier.fillMaxSize().background(HoshinoTheme.colors.bg)) { content() } } }
        compose.mainClock.advanceTimeBy(16); compose.waitForIdle()
    }

    @Test fun levelsLight() = levels(false)
    @Test fun levelsDark() = levels(true)
    private fun levels(dark: Boolean) {
        theme(dark)
        var current by mutableStateOf(ReasoningEffort.Off)
        page(dark) { Sheet(current) }
        for (level in listOf(ReasoningEffort.Off, ReasoningEffort.Medium, ReasoningEffort.High, ReasoningEffort.XHigh)) {
            // 自动推进时钟直到空闲：手动时钟下逐档改状态偶尔拍到上一档（m2.32 发现 off/medium、high/xhigh 两两同图）
            compose.mainClock.autoAdvance = true; compose.runOnIdle { current = level }; compose.waitForIdle(); compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(1500); compose.waitForIdle()
            shot("32-slider-${level.key}", dark)
        }
    }

    @Test fun maxShimmerLight() = maxShimmer(false)
    @Test fun maxShimmerDark() = maxShimmer(true)
    private fun maxShimmer(dark: Boolean) {
        theme(dark); page(dark) { Sheet(ReasoningEffort.Max, protocol = ProviderProtocol.Anthropic) }
        // 流光走到轨道中段的那一帧
        compose.mainClock.advanceTimeBy(1700); compose.waitForIdle()
        shot("32-slider-max-shimmer", dark)
    }

    @Test fun ultraLight() = ultra(false)
    @Test fun ultraDark() = ultra(true)
    private fun ultra(dark: Boolean) {
        theme(dark)
        var level by mutableStateOf(ReasoningEffort.Max)
        page(dark) { Sheet(level, onChange = { level = it }) }
        compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        compose.runOnIdle { level = ReasoningEffort.Ultra }
        // 进入特效中段（脉冲环 + 粒子 + 彩色流动）
        compose.mainClock.advanceTimeBy(320); compose.waitForIdle()
        shot("32-slider-ultra-burst", dark)
        // 结束后静态彩色
        compose.mainClock.advanceTimeBy(2000); compose.waitForIdle()
        shot("32-slider-ultra", dark)
    }

    @Test fun nonNativeModel() {
        theme(false); page(false) { Sheet(ReasoningEffort.Ultra, native = false) }
        compose.mainClock.advanceTimeBy(2500); compose.waitForIdle()
        shot("32-slider-ultra-prompt-model", false)
    }

    private val tasks = listOf(
        SubTask("0", "调研 DSH Go 的子代理实现", "子代理", TaskStatus.Done, 1f, steps = listOf(
            SubStep("a", "web_search", """{"query":"dsh-go subagent"}""", TaskStatus.Done, 0, 1800),
            SubStep("b", "web_fetch", """{"url":"https://github.com/ccch1mneyyy/dsh-go"}""", TaskStatus.Done, 0, 2400),
            SubStep("c", "read", """{"file_path":"/root/workspace/notes/dsh-go.md"}""", TaskStatus.Done, 0, 40)), durationMs = 21_400, startedAt = System.currentTimeMillis() - 30_000, tokensIn = 9_800, tokensOut = 1_900, effort = "high"),
        SubTask("1", "读 Mika 的推理设置代码", "子代理", TaskStatus.Running, 0.5f, steps = listOf(
            SubStep("a", "bash", """{"command":"rg -n effort app/src"}""", TaskStatus.Done, 0, 300),
            SubStep("b", "read", """{"file_path":"/root/workspace/mika/Settings.kt"}""", TaskStatus.Running, 0, 0)), startedAt = System.currentTimeMillis() - 30_000, effort = "high"),
        SubTask("2", "核对 Claude Code 文档", "子代理", TaskStatus.Pending, 0f, effort = "high"),
    )

    @Test fun ultraStepsLight() = ultraSteps(false)
    @Test fun ultraStepsDark() = ultraSteps(true)
    private fun ultraSteps(dark: Boolean) {
        theme(dark)
        val group = ChatItem.Subagents("ultra:tool-1", "Ultra · 3 个子代理并行", false, tasks)
        val think = ChatItem.Thinking("th", "把任务拆成三块并行：竞品实现、Mika 代码、官方文档。", false, 0L, 4200L)
        val step = (StepRules.stream(listOf(group))[0] as StreamEntry.StepEntry).step
        page(dark) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)) {
                StepLine(StepRules.of(think), MessageActions(), false)
                StepLine(step, MessageActions(), true)
            }
        }
        compose.mainClock.advanceTimeBy(800); compose.waitForIdle()
        shot("32-ultra-subagent-steps", dark)
    }
}
