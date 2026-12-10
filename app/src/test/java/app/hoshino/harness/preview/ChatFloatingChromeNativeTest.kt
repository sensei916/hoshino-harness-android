package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ContextUsage
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.chat.ContextUsageSheet
import app.hoshino.harness.ui.chat.ModelPickerSheet
import app.hoshino.harness.ui.chat.VoiceFloat
import app.hoshino.harness.ui.chat.VoiceHoldController
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import app.hoshino.harness.voice.VoiceInput
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.hoshino.bridge.voice.SpeechEvent
import dev.hoshino.bridge.voice.SpeechSession
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class ChatFloatingChromeNativeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private enum class Pane { Model, Context, Voice, Closed }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test fun sheetGripPreservesModelSelectionContextDismissalAndVoiceCancel() {
        val capture = System.getProperty("hoshino.previewOut")?.let { File(it).apply { mkdirs() } }
        System.setProperty("roborazzi.test.record", "true")
        val mode = mutableStateOf(ThemeMode.Dark)
        val style = mutableStateOf(ThemeStyle.Glass)
        val pane = mutableStateOf(Pane.Model)
        val chosen = mutableListOf<ModelRef>()
        val ref = ModelRef("local", "local-message-model")
        val models = listOf(Provider("local", "本地显示测试", "preview", ProviderProtocol.OpenAICompatible,
            "https://example.invalid", "", emptyList(), true,
            listOf(ModelInfo(ref.modelId, "样例模型", 64_000, 8_000, vision = false,
                reasoning = false, defaultEffort = ReasoningEffort.Medium))))
        var dismissals = 0
        var cancellations = 0
        val fakeSpeech = object : SpeechSession {
            override val events = emptyFlow<SpeechEvent>()
            override val live = true
            override fun release() = error("Cancellation must not complete or transmit the mock dictation.")
            override fun cancel() { cancellations++ }
        }
        lateinit var voice: VoiceHoldController
        compose.setContent {
            HoshinoTheme(mode = mode.value, style = style.value, motion = MotionLevel.Standard) {
                Box(Modifier.fillMaxSize().hoshinoBackdrop(), contentAlignment = Alignment.BottomCenter) {
                    when (pane.value) {
                        Pane.Model -> ModelPickerSheet(models, ref, ReasoningEffort.Medium, { chosen += it },
                            {}, {}, { pane.value = Pane.Closed }, showEffort = false)
                        Pane.Context -> ContextUsageSheet(
                            ContextUsage(28_000, 128_000, listOf("系统提示" to 4_000, "消息" to 24_000)),
                            {}, { dismissals++; pane.value = Pane.Closed })
                        Pane.Voice -> {
                            val scope = rememberCoroutineScope()
                            val c = remember(scope) { VoiceHoldController(VoiceInput.of(compose.activity), scope) }
                            voice = c
                            Box(Modifier.padding(horizontal = 12.dp, vertical = 92.dp)) { VoiceFloat(c, false) }
                        }
                        Pane.Closed -> Unit
                    }
                }
            }
        }
        fun settle() {
            compose.mainClock.advanceTimeBy(520)
            compose.waitForIdle()
        }
        fun shot(name: String) { capture?.let { captureScreenRoboImage(File(it, "$name.png").path) } }
        settle()
        compose.onNodeWithText("样例模型").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(ref), chosen) }
        shot("chat-floating-model-glass-dark")
        compose.runOnIdle { style.value = ThemeStyle.Original }
        settle()
        shot("chat-floating-model-original-dark")
        compose.runOnIdle { style.value = ThemeStyle.Glass; mode.value = ThemeMode.Light; pane.value = Pane.Context }
        settle()
        compose.onNodeWithText("系统提示").assertIsDisplayed()
        shot("chat-floating-context-glass-light")
        val handle = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss), useUnmergedTree = true).onFirst()
        handle.performSemanticsAction(SemanticsActions.Dismiss)
        settle()
        compose.runOnIdle { assertEquals(1, dismissals); pane.value = Pane.Voice }
        compose.waitForIdle()
        compose.runOnIdle {
            voice.hold.press(fakeSpeech)
            voice.hold.onEvent(SpeechEvent.Level(.62f))
            voice.hold.onEvent(SpeechEvent.Partial("这是一段示例听写", ""))
        }
        compose.onNodeWithText("这是一段示例听写").assertIsDisplayed()
        shot("chat-floating-voice-glass-light")
        compose.runOnIdle {
            voice.hold.armCancel(true)
            voice.hold.release()
            assertEquals(1, cancellations)
        }
        compose.waitForIdle()
        compose.onNodeWithText("这是一段示例听写").assertDoesNotExist()
    }
}
