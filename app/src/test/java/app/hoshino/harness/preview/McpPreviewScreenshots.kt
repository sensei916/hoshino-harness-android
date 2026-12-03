package app.hoshino.harness.preview

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.FakeHarnessClient
import app.hoshino.harness.core.HarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.McpServer
import app.hoshino.harness.core.McpStatus
import app.hoshino.harness.core.McpTool
import app.hoshino.harness.core.McpTransport
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.extensions.McpDetailScreen
import app.hoshino.harness.ui.extensions.McpScreen
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** m2.31 MCP 页面预览（列表 / 空状态 / 添加 / 详情）：-Phoshino.previewOut=<目录> 时写图，平时等同冒烟测试。 */
class McpPreviewClient(rows: List<McpServer>, private val base: FakeHarnessClient = FakeHarnessClient()) : HarnessClient by base {
    override val mcpServers: StateFlow<List<McpServer>> = MutableStateFlow(rows)
    override suspend fun refreshMcp() {}
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class McpPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out: File = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").also { it.mkdirs() }
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val demo = listOf(
        McpServer("filesystem", "filesystem", McpTransport.Stdio, "npx -y @modelcontextprotocol/server-filesystem /root/workspace", "", false, McpStatus.Connected,
            listOf(McpTool("read_text_file", "Read the complete contents of a file as text", true), McpTool("write_file", "Create a new file or overwrite an existing file", true),
                McpTool("list_directory", "Get a detailed listing of all files and directories", true), McpTool("move_file", "Move or rename files and directories", false)),
            kind = "stdio", trusted = true, serverInfo = "secure-filesystem-server 0.2.0",
            logs = listOf("09:41:02 启动 npx -y @modelcontextprotocol/server-filesystem /root/workspace", "09:41:05 stderr: Secure MCP Filesystem Server running on stdio", "09:41:05 已连接（stdio，协议 2025-06-18） · secure-filesystem-server 0.2.0，工具 4 个")),
        McpServer("github", "github", McpTransport.Http, "https://api.githubcopilot.com/mcp/", "", true, McpStatus.Connected,
            (1..12).map { McpTool("tool_$it", "GitHub tool $it", true) }, kind = "streamable", serverInfo = "github-mcp-server 0.20"),
        McpServer("linear", "linear", McpTransport.Http, "https://mcp.linear.app/sse", "", false, McpStatus.NeedsAuth, emptyList(), kind = "sse", error = "需要授权：在浏览器中完成登录"),
        McpServer("time", "time", McpTransport.Stdio, "uvx mcp-server-time", "", false, McpStatus.Error, emptyList(), kind = "stdio", error = "MCP 服务器 time 连接失败：spawn uvx ENOENT"),
    )

    @Before fun setUp() { System.setProperty("roborazzi.test.record", "true") }

    private fun theme(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE).edit().putString("theme", if (dark) "Dark" else "Light").putString("motion", "standard").commit()
    }
    private fun page(dark: Boolean, rows: List<McpServer>, content: @Composable (ConfigViewModel) -> Unit) {
        Hoshino.client = McpPreviewClient(rows)
        val vm = ConfigViewModel()
        compose.setContent { HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light) { Box(Modifier.fillMaxSize().background(HoshinoTheme.colors.bg)) { content(vm) } } }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(2_000); compose.waitForIdle()
    }
    private fun shot(name: String, dark: Boolean) = compose.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)

    @Test fun listLight() = list(false)
    @Test fun listDark() = list(true)
    private fun list(dark: Boolean) { theme(dark); page(dark, demo) { McpScreen(it, {}) }; shot("31-mcp-list", dark) }

    @Test fun empty() { theme(false); page(false, emptyList()) { McpScreen(it, {}) }; shot("31-mcp-empty", false) }

    @Test fun addForm() {
        theme(false); page(false, demo) { McpScreen(it, {}) }
        compose.onNodeWithContentDescription("添加服务器").performClick(); compose.waitForIdle(); compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle()
        captureScreenRoboImage(File(out, "31-mcp-add-form-light.png").path)
        compose.onNodeWithText("远程 HTTP").performClick(); compose.waitForIdle(); compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        captureScreenRoboImage(File(out, "31-mcp-add-http-light.png").path)
        compose.onNodeWithText("粘贴 JSON").performClick(); compose.waitForIdle(); compose.mainClock.advanceTimeBy(600); compose.waitForIdle()
        captureScreenRoboImage(File(out, "31-mcp-add-json-light.png").path)
    }

    @Test fun detailLight() = detail(false, "filesystem", "31-mcp-detail")
    @Test fun detailDark() = detail(true, "filesystem", "31-mcp-detail")
    @Test fun detailAuth() = detail(false, "linear", "31-mcp-detail-auth")
    private fun detail(dark: Boolean, name: String, file: String) { theme(dark); page(dark, demo) { McpDetailScreen(it, name, {}) }; shot(file, dark) }
}
