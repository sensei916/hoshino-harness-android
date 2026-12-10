package app.hoshino.harness.preview

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.Plugin
import app.hoshino.harness.core.PluginCategory
import app.hoshino.harness.core.PluginSource
import app.hoshino.harness.market.MarketNetSettings
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.ui.components.GlassMenuFlight
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.LocalGlassMenuFlight
import app.hoshino.harness.ui.extensions.InstalledPlugin
import app.hoshino.harness.ui.extensions.MarketCard
import app.hoshino.harness.ui.extensions.MarketDetail
import app.hoshino.harness.ui.extensions.MarketDetailContent
import app.hoshino.harness.ui.extensions.MarketDiscoverContent
import app.hoshino.harness.ui.extensions.MarketInstalledContent
import app.hoshino.harness.ui.extensions.MarketOption
import app.hoshino.harness.ui.extensions.MarketPage
import app.hoshino.harness.ui.extensions.MarketSource
import app.hoshino.harness.ui.extensions.MarketSourcesContent
import app.hoshino.harness.ui.extensions.MarketVersion
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
 * m2.29 插件市场预览图：发现 / 加载 / 失败 / 详情 / 已安装 / 索引源，浅色 + 深色。
 * ./gradlew -x verifyKernelAssets :app:testArm64DebugUnitTest --tests 'app.hoshino.harness.preview.MarketPreviewScreenshots' -Phoshino.previewOut=<目录>
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class MarketPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out: File = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").also { it.mkdirs() }
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() { System.setProperty("roborazzi.test.record", "true") }

    private fun render(name: String, dark: Boolean, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE).edit().putString("motion", "off").commit()
        compose.setContent { HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light, style = ThemeStyle.parse(System.getProperty("hoshino.previewStyle"))) { content() } }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(1_500); compose.waitForIdle()
        compose.onRoot().captureRoboImage(File(out, "market-$name-${if (dark) "dark" else "light"}.png").path)
    }

    private val now = System.currentTimeMillis() / 1000
    private val sources = listOf(
        MarketSource("https://cdn.jsdelivr.net/npm/dsh-plugin-catalog/index.json", "Awesome DSH Plugin 插件精选", 7425, null, true, System.currentTimeMillis()),
        MarketSource("https://api.dshfind.com/market/dsh-index.json", "dshfind", 6812, null, true),
        MarketSource("https://dshopen.org/index.json", "开放插件市场", null, "索引读取失败（dshopen.org）\n· dshopen.org：超时", true),
        MarketSource("https://example.com/my/index.json", "团队私有索引", 12, null, false),
    )
    private val cards = listOf(
        MarketCard("dsh-kanban", "看板", "把 Agent 的任务拆成看板卡片，拖动排序、批量下发。", "", "goodandready", "workflow", "0.2.47", true, "available", null, published = now - 2 * 86400),
        MarketCard("dsh-token-rmb", "Token 人民币计价", "按实时汇率把用量换算成人民币，显示在每轮回复下面。", "", "kialajin", "usage", "0.1.0", true, "installed", "0.1.0", published = now - 9 * 86400),
        MarketCard("dsh-think-translate", "思考翻译", "把模型的英文思考过程实时翻成中文。", "", "zzerx", "tools", "1.2.26", true, "update", "1.2.20", published = now - 86400),
        MarketCard("dsh-mcp-tunnel", "MCP 隧道", "把本机 MCP 服务器安全地暴露给远端会话。", "", "dsh-labs", "tools", "0.1.0", true, "available", null, published = now - 40 * 86400),
        MarketCard("dsh-agent-frugality", "省 Token 模式", "自动裁剪上下文与工具输出，长任务省一半费用。", "", "frugal", "agi", null, false, "available", null, latest = "0.1.7", requires = ">=0.2.3-alpha.2", published = now - 5 * 86400),
        MarketCard("dsh-session-workbench", "会话工作台", "多会话并排对比、批量重放、导出评测报告。", "", "workbench", "session", "1.0.3", true, "available", null, published = now - 120 * 86400),
        MarketCard("dsh-perf-hud", "性能 HUD", "实时显示首字延迟、吞吐与工具耗时。", "", "perf", "tools", "1.1.0", true, "available", null, published = now - 300 * 86400),
        MarketCard("dsh-term-dict", "术语词典", "为团队维护统一术语，回复中自动标注。", "", "dict", "knowledge", "0.2.4", true, "available", null, published = now - 700 * 86400),
    )
    private val page = MarketPage("Awesome DSH Plugin 插件精选", 5801, 1624,
        listOf(MarketOption("tools", "工具与能力", 1820), MarketOption("workflow", "工作流", 640), MarketOption("usage", "用量与计费", 230), MarketOption("memory", "记忆", 412), MarketOption("session", "会话与消息", 380)),
        cards, null)
    private val tasks = mapOf("dsh-mcp-tunnel" to MarketTask("dsh-mcp-tunnel", MarketTask.Phase.Downloading, 61_000, 216_949, "cdn.npmmirror.com"))

    @Composable private fun screen(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
        Column(Modifier.fillMaxSize().hoshinoBackdrop().statusBarsPadding(), content = content)

    @Test fun discoverLight() = discover(false)
    @Test fun discoverDark() = discover(true)
    private fun discover(dark: Boolean) = render("discover", dark) {
        screen { MarketDiscoverContent(sources, sources[0].url, "", "", "popular", page, cards, false, null, tasks, false) }
    }

    @Test fun searchLight() = search(false)
    private fun search(dark: Boolean) = render("search", dark) {
        screen { MarketDiscoverContent(sources, sources[0].url, "token", "usage", "latest", page.copy(total = 2, hiddenWeb = 0, stale = true, fetchedAt = System.currentTimeMillis() - 3 * 3600_000), cards.filter { it.name.contains("token") || it.name.contains("frugal") }, false, null, emptyMap(), false) }
    }

    @Test fun loadingLight() = render("loading", false) { screen { MarketDiscoverContent(sources, sources[0].url, "", "", "popular", null, emptyList(), true, null, emptyMap(), false) } }

    @Test fun errorLight() = error(false)
    @Test fun errorDark() = error(true)
    private fun error(dark: Boolean) = render("error", dark) {
        screen { MarketDiscoverContent(sources, sources[0].url, "", "", "popular", null, emptyList(), false,
            "索引读取失败（cdn.jsdelivr.net）\n· fastly.jsdelivr.net：超时\n· gcore.jsdelivr.net：连接被重置\n· cdn.jsdelivr.net：域名解析失败（DNS）\n· unpkg.com：HTTP 403\n· npmmirror 包：超时", emptyMap(), false) }
    }

    private val detail = MarketDetail(cards[2], "https://github.com/zzerx/dsh-think-translate#readme", "https://github.com/zzerx/dsh-think-translate", listOf("dsh-plugin", "translate", "reasoning"),
        listOf(MarketVersion("1.2.26", now - 86400, false, true, null, "npm dsh-think-translate@1.2.26"), MarketVersion("1.2.20", now - 20 * 86400, false, true, ">=0.2.2-rc.1", "npm dsh-think-translate@1.2.20", loose = true), MarketVersion("1.3.0-rc.1", now - 3600, true, false, ">=0.2.3-0", "npm dsh-think-translate@1.3.0-rc.1")),
        "Awesome DSH Plugin 插件精选", sources[0].url, "工具与能力")
    private val readme = "# 思考翻译\n\n把模型的英文思考过程**实时**翻译成中文，显示在「过程」里。\n\n## 用法\n\n1. 安装后在设置里选翻译模型\n2. 对话时展开「过程」即可看到中文\n\n- 支持 DeepSeek / OpenAI 兼容接口\n- 只翻思考，不改回答"

    @Test fun detailLight() = detail(false)
    @Test fun detailDark() = detail(true)
    private fun detail(dark: Boolean) = render("detail", dark) { MarketDetailContent(cards[2], detail, null, readme, null) }

    @Test fun detailIncompatibleLight() = render("detail-incompatible", false) {
        MarketDetailContent(cards[4], detail.copy(card = cards[4], versions = listOf(MarketVersion("0.1.7", now - 5 * 86400, false, false, ">=0.2.3-alpha.2", "npm dsh-agent-frugality@0.1.7"))), null, "",
            MarketTask("dsh-agent-frugality", MarketTask.Phase.Failed, error = "下载插件包失败\n· cdn.npmmirror.com：HTTP 404\n· registry.npmjs.org：超时"))
    }

    private val installed = listOf(
        InstalledPlugin("dsh-think-translate", "dsh-think-translate", "思考翻译", "把模型的英文思考过程实时翻成中文。", "", "zzerx", "1.2.20", "1.2.26", true, sources[0].url, null),
        InstalledPlugin("dsh-token-rmb", "dsh-token-rmb", "Token 人民币计价", "按实时汇率把用量换算成人民币。", "", "kialajin", "0.1.0", "0.1.0", false, sources[0].url, null),
        InstalledPlugin("@goodandready/dsh-kanban", "goodandready-dsh-kanban", "看板", "把 Agent 的任务拆成看板卡片。", "", "goodandready", "0.2.47", "0.2.47", false, sources[0].url, null),
    )
    private val plugins = listOf(
        Plugin("dsh-think-translate", "思考翻译", "dsh-think-translate", "1.2.20", true, PluginSource.Local, PluginCategory.Tool, ""),
        Plugin("dsh-token-rmb", "Token 人民币计价", "dsh-token-rmb", "0.1.0", false, PluginSource.Local, PluginCategory.Tool, ""),
        Plugin("goodandready-dsh-kanban", "看板", "@goodandready/dsh-kanban", "0.2.47", true, PluginSource.Local, PluginCategory.Tool, ""),
        Plugin("my-tools", "my-tools", "github:me/my-tools", "0.0.3", true, PluginSource.Git, PluginCategory.Tool, "自己写的小工具集合"),
        Plugin("android-phone", "android-phone", "@hoshino/android-phone", "0.2.1", true, PluginSource.BuiltIn, PluginCategory.Tool, ""),
        Plugin("hoshino-m2", "hoshino-m2", "@hoshino/m2", "0.2.1", true, PluginSource.BuiltIn, PluginCategory.Tool, ""),
    )

    @Test fun changingSourceUsesOnlyTheOptedInFlightAndClosesCleanly() {
        val fixture = sources.take(2)
        var chosen: String? = null
        var flight: GlassMenuFlight? = null
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Light, style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                GlassMenuFlightHost {
                    val host = LocalGlassMenuFlight.current
                    SideEffect { flight = host }
                    screen {
                        MarketDiscoverContent(
                            fixture, fixture.first().url, "", "", "popular", null, cards, false,
                            null, emptyMap(), false, onSource = { chosen = it },
                        )
                    }
                }
            }
        }
        val key = compose.onNodeWithText("dshfind")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText(fixture.first().title).performClick()
            menuFrames("source", 0..27)
            compose.runOnIdle { assertTrue(flight?.pose != null) }
            key.assertIsDisplayed().assertIsEnabled().performClick()
            menuFrames("source", 28..39)
            key.assertDoesNotExist()
            compose.runOnIdle { assertEquals(fixture.last().url, chosen) }
            menuFrames("source", 30..52)
            repeat(22) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            compose.runOnIdle { assertEquals(null, flight?.pose) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun installedPlainMenuOpensAndUpdatesTheCorrectRow() {
        var configured: String? = null
        var flight: GlassMenuFlight? = null
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Dark, style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                GlassMenuFlightHost {
                    val host = LocalGlassMenuFlight.current
                    SideEffect { flight = host }
                    screen { MarketInstalledContent(installed.take(2), plugins.take(2), emptyMap(), onConfig = { configured = it.id }) }
                }
            }
        }
        val config = compose.onNodeWithText("配置文件")
        val buttons = compose.onAllNodesWithContentDescription("更多")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            buttons[1].assertIsDisplayed().performClick()
            menuFrames("installed", 0..27)
            compose.runOnIdle { assertEquals(null, flight?.pose) }
            config.assertIsDisplayed().assertIsEnabled().performClick()
            menuFrames("installed", 28..39)
            config.assertDoesNotExist()
            compose.runOnIdle { assertEquals(plugins[1].id, configured); assertEquals(null, flight?.pose) }
            buttons[0].assertIsDisplayed().performClick()
            repeat(22) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            config.assertIsDisplayed().performClick()
            repeat(14) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            compose.runOnIdle { assertEquals(plugins[0].id, configured) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    private fun menuFrames(menu: String, range: IntRange) {
        val capture = System.getProperty("hoshino.previewOut") != null
        for (i in range) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            if (capture) captureScreenRoboImage(File(out, "market-flight-$menu-%02d.png".format(i)).path)
        }
    }

    @Test fun installedLight() = installed(false)
    @Test fun installedDark() = installed(true)
    private fun installed(dark: Boolean) = render("installed", dark) { screen { MarketInstalledContent(installed, plugins, mapOf("dsh-think-translate" to MarketTask("dsh-think-translate", MarketTask.Phase.Done))) } }

    @Test fun installedEmptyLight() = render("installed-empty", false) { screen { MarketInstalledContent(emptyList(), plugins.filter { it.source == PluginSource.BuiltIn }, emptyMap()) } }

    @Test fun sourcesLight() = sourcesShot(false)
    @Test fun sourcesDark() = sourcesShot(true)
    private fun sourcesShot(dark: Boolean) = render("sources", dark) { screen { MarketSourcesContent(sources, MarketNetSettings(), false) } }
}
