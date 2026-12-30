package app.hoshino.harness.preview

import android.app.Application
import app.hoshino.harness.BuildConfig
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.chat.ChatScreen
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Real Compose touch entry to a real localhost DSH process, without model calls or device gestures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w390dp-h844dp-port-mdpi")
class BundledChatEntryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun switchFromChatOpenDashboardAndReturnWithoutLosingDraft() {
        val entry = System.getenv("HOSHINO_TEST_NODE_ENTRY")
        assumeTrue("Extract the shipping dist to run this integration", !entry.isNullOrBlank())
        val launcher = ExtractedKernelLauncher(requireNotNull(entry))
        val context = ApplicationProvider.getApplicationContext<Application>()
        val original = Hoshino.client
        // Robolectric does not implement hardware-backed AndroidKeyStore. Only this test holds a temporary identity in RAM.
        val identity = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val client = DshHarnessClient(context, launcher, MeshIdentityStore { value ->
            identity.updateAndGet { previous -> previous ?: value.ifBlank { null } }
        })
        val workspace = File(context.filesDir, "prewarm-test/workspace")
        Hoshino.resetStore()
        Hoshino.client = client
        val pill = "选择内核或打开交付控制台"
        val draft = "保留这行草稿"
        val trace = mutableListOf<String>()
        val dir = System.getProperty("hoshino.previewOut")?.let { File(it,"entry").apply { mkdirs() } }
        System.setProperty("roborazzi.test.record","true")
        fun shot(name: String) {
            ui.waitForIdle()
            if (dir != null) captureScreenRoboImage(File(dir,"$name.png").path)
            trace.add(name)
        }
        try {
            val sid = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                client.startKernel()
                withTimeout(45_000) {
                    client.connection.first { it == ConnectionState.Connected }
                    client.runtime.state.first { it.startupSummary.contains("会话列表同步") }
                }
                val id = client.api().rpc("session/create",JSONObject().put("cwd",workspace.path)).getString("sessionId")
                client.refreshSessions()
                withTimeout(10_000) { client.sessions.first { rows -> rows.any { it.id == id } } }
                client.api().follow(id)
                id
            }
            fun mode() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                client.control("m4",JSONObject().put("op","status").put("sessionId",sid)).getString("choice")
            }
            assertEquals("auto", mode())
            lateinit var vm: ChatViewModel
            ui.runOnUiThread { vm = ChatViewModel(); vm.openSession(sid) }
            ui.setContent {
                HoshinoTheme(mode = ThemeMode.Dark, motion = MotionLevel.Off) { ChatScreen(vm,false,{},{}) }
            }
            ui.onNodeWithTag("direct-compose-input").performTextInput(draft)
            shot("01-chat")
            fun openMenu() {
                ui.onNodeWithContentDescription(pill).assertIsDisplayed().performTouchInput { click() }
                ui.onNodeWithText("交付控制台").assertIsDisplayed()
            }
            openMenu()
            shot("02-menu")
            val family = "M" + BuildConfig.VERSION_NAME.substringAfter("-m").removeSuffix(".0")
            ui.waitUntil(12_000) { ui.onAllNodesWithText("运行环境 · $family").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("运行环境 · $family").assertIsDisplayed().performTouchInput { click() }
            val live = "当前内核  $family · Build " + BuildConfig.VERSION_CODE
            ui.waitUntil(12_000) { ui.onAllNodesWithText(live).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(live).assertIsDisplayed()
            if (!System.getenv("HOSHINO_TEST_KERNEL_SHA").isNullOrEmpty())
                ui.onNodeWithText("应用与内核版本一致").assertIsDisplayed()
            if (dir != null) captureScreenRoboImage(File(dir.parentFile, "runtime.png").path)
            ui.onNodeWithText("刷新").performTouchInput { click() }
            ui.onNodeWithText("关闭").performTouchInput { click() }
            ui.onNodeWithTag("direct-compose-input").assertTextEquals(draft,includeEditableText = true)
            openMenu()
            ui.onNodeWithText("DSH").assertIsEnabled().performTouchInput { click() }
            ui.waitUntil(12_000) { mode() == "dsh" }
            shot("03-dsh")
            openMenu()
            ui.onNodeWithText("交付控制台").performTouchInput { click() }
            ui.onNodeWithTag("delivery-hud").assertIsDisplayed()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("八域验收").fetchSemanticsNodes().isNotEmpty() }
            shot("04-hud")
            ui.onNodeWithTag("hud-tab-4").performScrollTo().performTouchInput { click() }
            ui.onNodeWithText("账号额度池").assertIsDisplayed()
            shot("05-quota")
            ui.onNodeWithTag("hud-tab-6").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("这个会话还没有夜间任务", substring = true).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("任务晨报").assertIsDisplayed()
            shot("05b-missions")
            ui.onNodeWithTag("hud-tab-5").performScrollTo().performTouchInput { click() }
            ui.onNodeWithTag("hive-panel").assertIsDisplayed()
            ui.onNodeWithText("共享本机").performTouchInput { click() }
            ui.onNodeWithText("向主手机共享虚拟屏").performScrollTo().assertIsNotEnabled()
            shot("05c-share")
            ui.onNodeWithText("添加设备").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("复制主手机公钥").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("核对指纹并配对").performScrollTo().assertIsNotEnabled()
            ui.onNodeWithText("暂时无法读取本机配对状态", substring = true).assertDoesNotExist()
            shot("05d-pair")
            val seed = File(workspace, "library.sqlite")
            val process = ProcessBuilder("node", "-e",
                "const db=new (require('node:sqlite').DatabaseSync)(process.argv[1]);" +
                    "db.exec('CREATE TABLE author(id INTEGER PRIMARY KEY, name TEXT);" +
                    "CREATE TABLE book(id INTEGER PRIMARY KEY, author_id INTEGER REFERENCES author(id), title TEXT)');db.close()", seed.path)
                .redirectErrorStream(true).start()
            assertEquals(0, process.waitFor())
            ui.onNodeWithTag("hud-tab-7").performScrollTo().performTouchInput { click() }
            ui.onNodeWithText("数据库工作台").assertIsDisplayed()
            ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("db-file"))).performTextInput("library.sqlite")
            ui.waitUntil(12_000) { ui.onAllNodes(hasTestTag("db-open") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("db-open").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithTag("db-table-book").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("db-table-book").performScrollTo().performTouchInput { click() }
            ui.onNodeWithTag("db-field-author_id").performScrollTo().performTouchInput { click() }
            ui.onNodeWithTag("db-explain").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("包含全表扫描").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("SCAN book", substring = true).performScrollTo().assertIsDisplayed()
            shot("05e-explain")
            ui.onNodeWithTag("db-plan").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("副本正反向预演通过").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("DROP INDEX", substring = true).performScrollTo().assertIsDisplayed()
            shot("05f-migrate")
            ui.onNodeWithTag("db-er").performScrollTo().performTouchInput { click() }
            ui.onNodeWithContentDescription("引用").performScrollTo().assertIsDisplayed()
            shot("05g-er")
            ui.onNodeWithTag("lab-net").performScrollTo().performTouchInput { click() }
            ui.onNodeWithText("429").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodes(hasTestTag("net-start") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("net-start").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithTag("net-sample").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("net-sample").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("模拟响应 429", substring = true).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("OpenAPI 3.1 和 curl").performScrollTo().assertIsDisplayed()
            shot("05h-route")
            ui.onNodeWithTag("net-close").performScrollTo().performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("已关闭 1 个调试端口").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("返回聊天").performTouchInput { click() }
            ui.onNodeWithTag("delivery-hud").assertDoesNotExist()
            ui.onNodeWithTag("direct-compose-input").assertTextEquals(draft,includeEditableText = true)
            openMenu()
            ui.onNodeWithText("双核自动").performTouchInput { click() }
            ui.waitUntil(12_000) { mode() == "auto" }
            assertEquals(sid, vm.currentId.value)
            assertEquals(1, launcher.launches.get())
            shot("06-return")
            val project=File(workspace,"orbit.svg")
            val shape="""<svg viewBox="0 0 360 220" width="360" height="220" xmlns="http://www.w3.org/2000/svg">
                <rect width="360" height="220" rx="18" fill="#122235"/>
                <circle cx="180" cy="110" r="66" fill="#56cfaf"/>
                <path d="M110 81 Q218 103 242 163" fill="none" stroke="#10253e" stroke-width="10"/>
                </svg>""".trimIndent()
            project.writeText(shape)
            openMenu()
            ui.onNodeWithText("多窗工作台").performTouchInput { click() }
            ui.onNodeWithTag("desk-root").assertIsDisplayed()
            ui.onNodeWithTag("desk-page-1").performTouchInput { click() }
            ui.waitUntil(18_000) { ui.onAllNodesWithContentDescription("静态 SVG 预览").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("desk-source").assertExists()
            shot("07-svg")
            project.writeText(shape.replace("#56cfaf","#79A9F3"))
            ui.onNodeWithTag("desk-refresh").performTouchInput { click() }
            ui.waitUntil(12_000) { ui.onAllNodesWithText("#79A9F3",substring=true).fetchSemanticsNodes().isNotEmpty() }
            shot("08-live")
            fun chord(code:Int, meta:Int) {
                ui.runOnUiThread {
                    val clock=android.os.SystemClock.uptimeMillis()
                    for(a in 0..1) {
                        val key=android.view.KeyEvent(clock,clock+a,a,code,0,meta)
                        if(a==0) assertTrue("Expected shortcut $code",ui.activity.dispatchKeyEvent(key))
                        else ui.activity.dispatchKeyEvent(key)
                    }
                }
            }
            val ctrl=android.view.KeyEvent.META_CTRL_ON
            val shift=android.view.KeyEvent.META_SHIFT_ON
            chord(android.view.KeyEvent.KEYCODE_K,ctrl)
            ui.onNodeWithTag("desk-palette").assertIsDisplayed()
            shot("09-commands")
            ui.onNodeWithTag("desk-search").performTextInput("额度")
            ui.onNodeWithTag("command-Screens").performTouchInput { click() }
            ui.onNodeWithTag("desk-monitor-2").performTouchInput { click() }
            ui.onNodeWithText("账号额度池").assertIsDisplayed()
            shot("10-quota")
            val embedded=runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                client.control("m4",JSONObject().put("op","status").put("sessionId",sid)).getBoolean("embedded")
            }
            val wanted=if(embedded) listOf("codex","dsh","auto") else listOf("dsh","auto")
            for(core in wanted) {
                chord(android.view.KeyEvent.KEYCODE_M,ctrl or shift)
                ui.waitUntil(12000) { mode()==core }
                ui.waitForIdle()
            }
            ui.onNodeWithTag("thumb-1").performTouchInput { click() }
            ui.onNodeWithTag("desk-conversation").assertIsDisplayed()
            ui.onNodeWithText("查看晨报").performScrollTo().performTouchInput { click() }
            ui.onNodeWithTag("desk-page-3").assertIsSelected()
            ui.onNodeWithTag("desk-home").performTouchInput { click() }
            ui.onNodeWithTag("direct-compose-input").assertTextEquals(draft,includeEditableText=true)
            assertEquals(sid,vm.currentId.value)
            assertEquals(1,launcher.launches.get())
            shot("11-draft")
            println("M4.5 workstation → mobile/control | SVG revision+palette | "+wanted+" | same session and input")
            println("M4 UI → local DSH: ${trace.joinToString()} | auto, dsh, auto | one process | draft retained")
        } finally {
            Hoshino.resetStore()
            Hoshino.client = original
            runBlocking {
                client.disposeAfterRestore()
                client.runtime.stopAndWait()
            }
        }
    }
}
