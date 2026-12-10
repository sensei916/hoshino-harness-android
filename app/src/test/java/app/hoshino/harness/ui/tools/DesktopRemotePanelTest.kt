package app.hoshino.harness.ui.tools

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.hoshino.harness.core.DesktopRemotePeer
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
// A real portrait viewport instead of Robolectric's very short default; include the owner-only input row.
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DesktopRemotePanelTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val uri = "hoshino-pc://pair?v=1&host=127.0.0.1&port=8742&pin=${"a1".repeat(32)}&code=${"d".repeat(43)}"
    private val frameName = "电脑共享的演示应用画面"
    private val singleFrame = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAAAkCAIAAAC2bqvFAAAAU0lEQVR4nO3PUQkAIBTAwBfIgHaxrCH8OITBAtxmnf11wwUNaEEDWtCAFjSgBQ1oQQNa0IAWNKAFDWhBA1rQgBY0oAUNaEEDWtCAFjSgBQ1owWMXuE43po83X5oAAAAASUVORK5CYII=")
    private fun input(raw: String) = ui.onNode(hasSetTextAction(), useUnmergedTree = true).performTextReplacement(raw)
    private fun injectFrameAndTapTarget(demo: Demo): SemanticsNodeInteraction {
        demo.frames.trySend(singleFrame).getOrThrow()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(frameName).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNodeWithContentDescription(frameName).performScrollTo().assertIsDisplayed()
    }

    private class Demo(private val ownerAllows: Boolean) : DesktopRemotePeer {
        val frames = Channel<ByteArray>(Channel.UNLIMITED)
        val taps = CopyOnWriteArrayList<Pair<Double,Double>>()
        @Volatile var closed = false
        override suspend fun pair() = ownerAllows
        override suspend fun frame() = frames.receive()
        override suspend fun tap(x: Double, y: Double) { check(ownerAllows && !closed); taps.add(x to y) }
        override suspend fun revoke() = close()
        override fun close() { closed = true; frames.close() }
    }

    @Test fun existingDesktopPageOpensNewPanelWithoutReplacingDsh() {
        ui.setContent { HoshinoTheme { DesktopSessionsScreen {} } }
        ui.onNodeWithText("连接令牌").assertExists()
        ui.onNodeWithText("已配对画面").performClick()
        ui.onNodeWithText("配对并查看").assertIsNotEnabled()
        input(uri.replace("127.0.0.1","8.8.8.8"))
        ui.onNodeWithText("格式不对", substring = true).assertExists()
        ui.onNodeWithText("配对并查看").assertIsNotEnabled()
        input(uri)
        ui.onNodeWithText("配对并查看").assertIsEnabled()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.onNodeWithText("配对并查看").assertIsNotEnabled()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("连接令牌").assertExists()
        ui.onNodeWithText("已配对画面").assertExists()
    }

    @Test fun onlyRealImageTapAfterBothGatesIsDeliveredAndOnStopDropsImageAndLease() {
        val demo = Demo(true)
        ui.setContent { HoshinoTheme { DesktopRemotePanel(onBack = {}, createPeer = { demo }) } }
        input(uri)
        ui.onNodeWithText("配对并查看").performClick()
        ui.onNodeWithText("已配对 · 电脑允许手动点按").assertExists()
        val target = injectFrameAndTapTarget(demo)
        target.performTouchInput { click(center) }
        ui.runOnIdle { assertTrue(demo.taps.isEmpty()) }
        ui.onNodeWithText("开启手动点按").performScrollTo().performClick()
        target.performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
        ui.waitUntil(3_000) { demo.taps.size == 1 }
        val (x,y) = demo.taps.single()
        assertEquals(0.5,x,0.03); assertEquals(0.5,y,0.03)
        ui.onNodeWithText("暂停画面").performScrollTo().performClick()
        ui.onNodeWithContentDescription(frameName).assertDoesNotExist()
        ui.onNodeWithText("关闭手动点按").assertDoesNotExist()
        ui.onNodeWithText("继续查看").performClick()
        injectFrameAndTapTarget(demo)
        ui.onNodeWithText("开启手动点按").assertExists()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertTrue(demo.closed)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.onNodeWithContentDescription(frameName).assertDoesNotExist()
        ui.onNodeWithText("配对并查看").assertIsNotEnabled()
        assertEquals(1, demo.taps.size)
    }

    @Test fun readOnlyLeaseCannotExposeTapControlAndExplicitDisconnectClears() {
        val demo = Demo(false)
        ui.setContent { HoshinoTheme { DesktopRemotePanel(onBack = {}, createPeer = { demo }) } }
        input(uri)
        ui.onNodeWithText("配对并查看").performClick()
        ui.onNodeWithText("已配对 · 仅查看").assertExists()
        ui.onNodeWithText("开启手动点按").assertDoesNotExist()
        injectFrameAndTapTarget(demo).performTouchInput { click(center) }
        ui.onNodeWithText("断开并清除").performScrollTo().performClick()
        ui.onNodeWithContentDescription(frameName).assertDoesNotExist()
        ui.onNodeWithText("配对并查看").assertIsNotEnabled()
        assertTrue(demo.closed); assertTrue(demo.taps.isEmpty())
    }
}
