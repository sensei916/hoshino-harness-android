package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.MorningBriefContent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MorningBriefTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @Test fun phoneActionsPreserveTargetAndNeverOfferUncertainRollback() {
        val actions = mutableListOf<Pair<String, String?>>()
        val report = JSONObject("""{"title":"测试样例","id":"fixture","done":1,"blocked":1,"tokens":40,"finished":true,
            "nodes":[{"title":"脚本","id":"w","phase":"PASSED","commit":"a1234567890abcdef","worktree":"git1","step":2,"steps":2},
            {"title":"回执待确认","id":"uncertain","phase":"BLOCKED_WITH_DIAGNOSTIC","hasPending":true,"worktree":"git2"}]}""")
        ui.setContent {
            HoshinoTheme(mode = ThemeMode.Light, motion = MotionLevel.Off) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MorningBriefContent(report, act = { action, node -> actions.add(action to node) })
                }
            }
        }
        ui.onNodeWithTag("mission-merge").performScrollTo().performTouchInput { click() }
        ui.onNodeWithTag("mission-info-w").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("提交  a1234567890a").assertExists()
        ui.onAllNodesWithText("回滚副本").assertCountEquals(1)
        ui.onNodeWithText("回滚副本").performScrollTo().performTouchInput { click() }
        ui.waitForIdle()
        assertEquals(listOf("merge" to null, "rollback" to "w"), actions)
    }
}
