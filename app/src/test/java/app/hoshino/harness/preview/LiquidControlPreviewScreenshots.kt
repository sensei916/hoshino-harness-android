package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.hoshino.harness.R
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.chat.Composer
import app.hoshino.harness.ui.chat.ComposerState
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.extensions.PluginsScreen
import app.hoshino.harness.ui.components.AppearanceMotionPreview
import app.hoshino.harness.ui.components.GlassMenuFlight
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.LocalGlassMenuFlight
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCheckbox
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HSlider
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Before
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
class LiquidControlPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").apply { mkdirs() }

    @Before fun enableCapture() { System.setProperty("roborazzi.test.record", "true") }

    @Test fun buttonsAndFieldsWhite() = buttons(ThemeMode.Light, "white")
    @Test fun buttonsAndFieldsBlack() = buttons(ThemeMode.Dark, "black")
    @Test fun selectorsWhite() = selectors(ThemeMode.Light, "white")
    @Test fun selectorsBlack() = selectors(ThemeMode.Dark, "black")

    private fun render(mode: ThemeMode, motion: MotionLevel = MotionLevel.Off, style: ThemeStyle = ThemeStyle.Glass, content: @Composable () -> Unit) {
        compose.setContent {
            HoshinoTheme(mode = mode, style = style, motion = motion) {
                Box(Modifier.fillMaxSize().hoshinoBackdrop(), contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun tabSpringFrames() {
        val chosen = mutableStateOf("全部")
        render(ThemeMode.Dark, MotionLevel.Standard) {
            Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("选中片 · 弹簧吸附", color = HoshinoTheme.colors.text, style = HoshinoTheme.type.headline)
                Segmented(listOf("全部", "会话", "文件"), chosen.value, { it }, { chosen.value = it }, liquidSelection = true)
            }
        }
        val hasOutput = System.getProperty("hoshino.previewOut") != null
        compose.mainClock.autoAdvance = false
        try {
            if (hasOutput) compose.onRoot().captureRoboImage(File(out, "liquid-motion-00.png").path)
            compose.runOnIdle { chosen.value = "文件" }
            val steps = if (hasOutput) List(34) { 16L } else listOf(96L, 144L, 320L)
            steps.forEachIndexed { index, ms ->
                compose.mainClock.advanceTimeBy(ms)
                compose.waitForIdle()
                if (hasOutput) {
                    val frame = (index + 1).toString().padStart(2, '0')
                    compose.onRoot().captureRoboImage(File(out, "liquid-motion-$frame.png").path)
                }
            }
            compose.runOnIdle { assertEquals("文件", chosen.value) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun verticalPointerCancellationDoesNotSwitchTabs() {
        val chosen = mutableStateOf("全部")
        val count = mutableStateOf(0)
        render(ThemeMode.Dark, MotionLevel.Standard) {
            Segmented(listOf("全部", "会话", "文件"), chosen.value, { it }, {
                chosen.value = it
                count.value++
            }, Modifier.widthIn(max = 360.dp).fillMaxWidth())
        }
        compose.onNodeWithText("会话").performTouchInput {
            down(center)
            moveBy(Offset(0f, 196f))
            up()
        }
        compose.runOnIdle {
            assertEquals("全部", chosen.value)
            assertEquals(0, count.value)
        }
        compose.onNodeWithText("文件").performClick()
        compose.runOnIdle {
            assertEquals("文件", chosen.value)
            assertEquals(1, count.value)
        }
    }

    private fun buttons(mode: ThemeMode, name: String) {
        val count = mutableStateOf(0)
        render(mode) {
            val c = HoshinoTheme.colors
            val input = remember { mutableStateOf("把想法写在这里") }
            Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("按钮与输入", color = c.text, style = HoshinoTheme.type.headline)
                HTextField(value = input.value, onValueChange = { input.value = it }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HButton("继续", { count.value++ }, style = BtnStyle.Primary)
                    HButton("稍后", {}, style = BtnStyle.Secondary)
                    HButton("不可用", {}, enabled = false)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HButton("发送", {}, style = BtnStyle.Accent)
                    HButton("停止", {}, style = BtnStyle.DangerSoft)
                }
            }
        }
        compose.onNodeWithText("继续").assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(out, "liquid-01-buttons-$name.png").path)
        compose.onNode(hasSetTextAction()).performTextReplacement("保留原生输入")
        compose.onNodeWithText("保留原生输入").assertIsDisplayed()
        compose.onNodeWithText("继续").performClick()
        compose.runOnIdle { assertEquals(1, count.value) }
    }

    @Test fun switchTapAndHorizontalFlickDoNotDoubleToggle() {
        val checked = mutableStateOf(false)
        var toggles = 0
        render(ThemeMode.Light, MotionLevel.Standard) {
            Box(Modifier.testTag("switch")) { HSettingsSwitch(checked.value, { checked.value = it; toggles++ }) }
        }
        val node = compose.onNodeWithTag("switch")
        node.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles) }
        node.performTouchInput { swipe(centerRight - Offset(20f, 0f), centerLeft + Offset(10f, 0f), 180L) }
        compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
        node.performTouchInput { down(center); moveBy(Offset(0f, 160f)); up() }
        compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
        node.performTouchInput { down(center); moveBy(Offset(125f, 0f)); cancel() }
        compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
    }

    @Test fun sliderRetainsBothEndpointsAndNativeSteps() {
        val value = mutableStateOf(.5f)
        render(ThemeMode.Dark, MotionLevel.Standard) {
            Box(Modifier.widthIn(max = 342.dp).fillMaxWidth().testTag("range")) {
                HSettingsSlider(value.value, { value.value = it }, 0f..1f, 3)
            }
        }
        val node = compose.onNodeWithTag("range")
        node.performTouchInput { click(centerLeft + Offset(3f, 0f)) }
        compose.runOnIdle { assertEquals(0f, value.value, .001f) }
        node.performTouchInput { swipe(centerLeft + Offset(4f, 0f), centerRight - Offset(4f, 0f), 300L) }
        compose.runOnIdle { assertEquals(1f, value.value, .001f) }
        node.performTouchInput { click(Offset(width * .31f, centerY)) }
        compose.runOnIdle { assertEquals(.25f, value.value, .001f) }
    }

    @Test fun rtlDirectionsAndDisabledControlKeepNativeMeaning() {
        val enabled = mutableStateOf(true)
        val checked = mutableStateOf(false)
        val value = mutableStateOf(.5f)
        var toggles = 0
        render(ThemeMode.Dark, MotionLevel.Off) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Column(Modifier.widthIn(max = 342.dp).fillMaxWidth()) {
                    Box(Modifier.testTag("rtl-switch")) {
                        HSettingsSwitch(checked.value, { checked.value = it; toggles++ }, enabled.value)
                    }
                    Box(Modifier.testTag("rtl-range")) { HSettingsSlider(value.value, { value.value = it }, 0f..1f, 3) }
                }
            }
        }
        val toggle = compose.onNodeWithTag("rtl-switch")
        val range = compose.onNodeWithTag("rtl-range")
        range.performTouchInput { click(centerLeft + Offset(4f, 0f)) }
        compose.runOnIdle { assertEquals(1f, value.value, .001f) }
        range.performTouchInput { click(centerRight - Offset(4f, 0f)) }
        compose.runOnIdle { assertEquals(0f, value.value, .001f) }
        toggle.performTouchInput { swipe(centerRight - Offset(14f, 0f), centerLeft + Offset(10f, 0f), 180L) }
        compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles); enabled.value = false }
        compose.onNode(hasAnyAncestor(hasTestTag("rtl-switch")) and isNotEnabled(), useUnmergedTree = true).assertExists()
        toggle.performTouchInput { click(center) }
        toggle.performTouchInput { swipe(centerLeft + Offset(10f, 0f), centerRight - Offset(14f, 0f), 180L) }
        compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles) }
    }

    @Test fun settingsCardUsesItsOwnOriginAndReturnsOnBackAndClose() {
        render(ThemeMode.Dark, MotionLevel.Standard) {
            AppearanceMotionPreview(Modifier.widthIn(max = 350.dp))
        }
        val hasOutput = System.getProperty("hoshino.previewOut") != null
        val trigger = compose.onNodeWithText("回弹")
        val dismiss = compose.onNodeWithContentDescription("关闭动效预览")
        fun capture(i: Int) {
            if (hasOutput) compose.onRoot().captureRoboImage(File(out, "anchor-motion-%02d.png".format(i)).path)
        }
        compose.mainClock.autoAdvance = false
        try {
            capture(0)
            trigger.performClick()
            repeat(28) { i ->
                compose.mainClock.advanceTimeBy(16)
                compose.waitForIdle()
                capture(i + 1)
            }
            dismiss.assertIsDisplayed()
            dismiss.performClick()
            repeat(28) { i ->
                compose.mainClock.advanceTimeBy(16)
                compose.waitForIdle()
                capture(i + 29)
            }
            dismiss.assertDoesNotExist()
            trigger.assertIsDisplayed()
            trigger.performClick()
            compose.mainClock.advanceTimeBy(64)
            val dispatcher = compose.activity.onBackPressedDispatcher
            compose.runOnIdle { dispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(800)
            compose.waitForIdle()
            dismiss.assertDoesNotExist()
            trigger.performClick()
            compose.mainClock.advanceTimeBy(800)
            dismiss.assertIsDisplayed()
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun plainNativeSortMenuReleasesTheNextTap() {
        val open = mutableStateOf(false)
        var otherTaps = 0
        var flight: GlassMenuFlight? = null
        val output = System.getProperty("hoshino.previewOut") != null
        render(ThemeMode.Dark, MotionLevel.Standard) {
            GlassMenuFlightHost {
                val host = LocalGlassMenuFlight.current
                SideEffect { flight = host }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 46.dp),
                        verticalArrangement = Arrangement.spacedBy(125.dp)) {
                        GlassFlightDropdown(open.value, { open.value = false },
                            anchor = { HButton("排序与筛选", { open.value = true }) }) {
                            HDropdownMenuItem(text = {
                                GlassFlightStaticLabel("按标题", HoshinoTheme.type.body, HoshinoTheme.colors.text)
                            }, onClick = { open.value = false })
                            HDropdownMenuItem(text = {
                                GlassFlightStaticLabel("按更新时间", HoshinoTheme.type.body, HoshinoTheme.colors.text)
                            }, onClick = { open.value = false })
                        }
                        HButton("下一次操作", { otherTaps++ })
                    }
                }
            }
        }
        val trigger = compose.onNodeWithText("排序与筛选")
        val item = compose.onNodeWithText("按标题")
        val next = compose.onNodeWithText("下一次操作")
        compose.mainClock.autoAdvance = false
        fun frame(n: Int) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle() // Let Android measure the separate popup window before the next virtual frame.
            if (output) captureScreenRoboImage(File(out, "menu-ink-%02d.png".format(n)).path)
        }
        try {
            trigger.performClick()
            for (i in 0..24) frame(i)
            item.assertIsDisplayed()
            compose.runOnIdle { assertEquals(null, flight?.pose) }
            item.performClick()
            for (i in 25..36) frame(i)
            item.assertDoesNotExist()
            compose.runOnIdle { assertEquals(null, flight?.pose) }
            next.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(1, otherTaps) }
            for (i in 37..50) frame(i)
            trigger.performClick()
            compose.mainClock.advanceTimeBy(520)
            item.assertIsDisplayed()
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun pluginInstallMenuDarkHasNoOpticalHost() {
        checkPluginInstallMenu(ThemeMode.Dark, "night")
    }

    @Test fun pluginInstallMenuLightUsesTheSameNativeRoute() {
        checkPluginInstallMenu(ThemeMode.Light, "day")
    }

    private fun checkPluginInstallMenu(mode: ThemeMode, name: String) {
        val vm = ConfigViewModel()
        var flight: GlassMenuFlight? = null
        val output = System.getProperty("hoshino.previewOut") != null
        render(mode, MotionLevel.Standard) {
            GlassMenuFlightHost {
                val host = LocalGlassMenuFlight.current
                SideEffect { flight = host }
                PluginsScreen(vm, onBack = {})
            }
        }
        val plus = compose.onNodeWithContentDescription("安装插件")
        val local = compose.onNodeWithText("本地链接")
        val importZip = compose.onNodeWithText("从本地 ZIP 导入")
        compose.mainClock.autoAdvance = false
        fun frame(n: Int) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle() // Let Android measure the separate popup window before the next virtual frame.
            if (output) captureScreenRoboImage(File(out, "plugin-flight-$name-%02d.png".format(n)).path)
        }
        fun closeNativeMenu() {
            // Host tests have no system hit-testing between windows. Give the real popup
            // its Android window-level outside event instead of changing app state.
            compose.runOnIdle {
                val popup = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .single { it.javaClass.simpleName == "PopupLayout" }
                val now = android.os.SystemClock.uptimeMillis()
                val event = android.view.MotionEvent.obtain(
                    now, now, android.view.MotionEvent.ACTION_OUTSIDE, -1f, -1f, 0,
                )
                try { popup.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        try {
            plus.assertIsDisplayed().performClick()
            for (i in 0..26) frame(i)
            compose.runOnIdle { assertEquals(null, flight?.pose) }
            importZip.assertIsDisplayed()
            closeNativeMenu()
            for (i in 27..39) frame(i)
            importZip.assertDoesNotExist()
            plus.performClick()
            repeat(44) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            local.assertIsDisplayed().assertIsEnabled()
            importZip.assertIsDisplayed().assertIsEnabled()
            closeNativeMenu()
            repeat(15) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            importZip.assertDoesNotExist()
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun composerGlassAttachmentFollowsPlusOnBlack() = checkComposerAttachment(ThemeMode.Dark)
    @Test fun composerGlassAttachmentFollowsPlusOnWhite() = checkComposerAttachment(ThemeMode.Light)

    @Test fun composerMenuRemeasuresAcrossASyntheticKeyboardInset() =
        checkComposerAttachment(ThemeMode.Light, reflow = true)

    private fun checkComposerAttachment(theme: ThemeMode, reflow: Boolean = false) {
        val bottomInset = mutableStateOf(34.dp)
        val draft = mutableStateOf(TextFieldValue("请整理文档", TextRange(5)))
        val chosen = mutableListOf<AttachmentKind>()
        var flight: GlassMenuFlight? = null
        val capture = !reflow && System.getProperty("hoshino.previewOut") != null
        val mode = if (theme == ThemeMode.Dark) "black" else "white"
        render(theme, MotionLevel.Standard) {
            GlassMenuFlightHost {
                val host = LocalGlassMenuFlight.current
                SideEffect { flight = host }
                Box(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 34.dp, bottom = bottomInset.value),
                    contentAlignment = Alignment.BottomCenter) {
                    Composer(
                        value = draft.value, onValueChange = { draft.value = it },
                        state = ComposerState(), running = false, queued = emptyList(),
                        presets = emptyList(), tier = PermissionTier.WorkspaceWrite,
                        modelLabel = "Astra", contextFraction = .24f, slashCommands = emptyList(),
                        fileSuggestions = emptyList(), onFileQuery = {}, onSend = {},
                        onStop = {}, onSteer = {}, onRemoveQueued = {},
                        onAddAttachment = { chosen += it }, onRemoveAttachment = {},
                        onPickPreset = {}, onTogglePlan = {}, onManagePresets = {},
                        onOpenTier = {}, onOpenModel = {}, onOpenContext = {}, onSlash = {},
                    )
                }
            }
        }
        val action = { id: Int -> compose.activity.getString(id) }
        val trigger = compose.onNodeWithContentDescription(action(R.string.attach_add))
        val workspace = compose.onNodeWithText(action(R.string.attach_workspace))
        val file = compose.onNodeWithText(action(R.string.attach_file))
        compose.mainClock.autoAdvance = false
        fun frame(i: Int) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            if (capture) captureScreenRoboImage(File(out, "composer-flight-$mode-%02d.png".format(i)).path)
        }
        try {
            trigger.assertIsDisplayed().performClick()
            if (!reflow) {
                for (i in 0..28) frame(i)
            } else {
                for (i in 0..11) frame(i)
                val before = compose.runOnIdle {
                    val f = requireNotNull(flight)
                    val pose = requireNotNull(f.pose)
                    assertTrue("reflow interrupts an opening measured pane", f.progress in 0.05f..0.95f)
                    pose.source to f.layoutEpoch
                }
                compose.runOnIdle { bottomInset.value = 130.dp }
                repeat(20) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
                compose.runOnIdle {
                    val f = requireNotNull(flight)
                    val pose = requireNotNull(f.pose)
                    assertTrue("measured trigger follows the simulated IME", pose.source.top < before.first.top - 90f)
                    assertTrue("the exact measured motion path rebased", f.layoutEpoch > before.second)
                    assertTrue(pose.pane.top < pose.source.top)
                }
                repeat(28) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            }
            val origin = compose.runOnIdle {
                val f = requireNotNull(flight)
                val pose = requireNotNull(f.pose)
                assertTrue(pose.opening && f.inputReady)
                assertTrue("the menu opens from the measured plus above the keyboard", pose.pane.top < pose.source.top)
                pose.source
            }
            file.assertIsDisplayed().assertIsEnabled().performClick()
            for (i in 29..32) frame(i)
            workspace.assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(AttachmentKind.File), chosen)
                assertEquals("请整理文档", draft.value.text)
                assertEquals(TextRange(5), draft.value.selection)
                val retiring = requireNotNull(requireNotNull(flight).pose)
                assertEquals(false, retiring.opening)
                assertEquals(origin, retiring.source)
                assertEquals(setOf(R.string.attach_file, R.string.attach_image, R.string.attach_camera, R.string.attach_workspace)
                    .map(action).toSet(), retiring.ink.map { it.layout.layoutInput.text.text }.toSet())
            }
            for (i in 33..55) frame(i)
            compose.mainClock.advanceTimeBy(240)
            compose.waitForIdle()
            compose.runOnIdle { assertEquals("retiring chrome goes away without keeping focus", null, requireNotNull(flight).pose) }
            trigger.performClick()
            repeat(40) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            workspace.assertIsDisplayed().performClick()
            repeat(35) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            workspace.assertDoesNotExist()
            compose.runOnIdle {
                assertEquals("请整理文档 @", draft.value.text)
                assertEquals(TextRange(7), draft.value.selection)
                assertEquals(listOf(AttachmentKind.File), chosen)
            }
        } finally { compose.mainClock.autoAdvance = true }
    }

    @Test fun reduceMotionAndRtlKeepTheNativeMenuOpenAndUsable() {
        val open = mutableStateOf(false)
        var hasFlight = true
        var tapped = false
        render(ThemeMode.Light, MotionLevel.Off) {
            GlassMenuFlightHost {
                val f = LocalGlassMenuFlight.current
                SideEffect { hasFlight = f != null }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.fillMaxSize().padding(22.dp), contentAlignment = Alignment.CenterEnd) {
                        GlassFlightDropdown(open.value, { open.value = false },
                            surface = app.hoshino.harness.appearance.LiquidSurface.ComposerAttachmentMenu, anchor = {
                            HButton("خيارات", { open.value = true })
                        }) {
                            HDropdownMenuItem(text = { Text("التاريخ") }, onClick = {
                                tapped = true
                                open.value = false
                            })
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("خيارات").performClick()
        compose.onNodeWithText("التاريخ").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(false, hasFlight); assertTrue(tapped) }
        compose.onNodeWithText("التاريخ").assertDoesNotExist()
    }

    @Test fun originalStyleKeepsTheStockPopupRoute() {
        val open = mutableStateOf(false)
        var hasFlight = true
        render(ThemeMode.Dark, MotionLevel.Standard, ThemeStyle.Original) {
            GlassMenuFlightHost {
                val f = LocalGlassMenuFlight.current
                SideEffect { hasFlight = f != null }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    GlassFlightDropdown(open.value, { open.value = false },
                            surface = app.hoshino.harness.appearance.LiquidSurface.ComposerAttachmentMenu, anchor = {
                        HButton("普通菜单", { open.value = true })
                    }) {
                        HDropdownMenuItem(text = { Text("原版选项") }, onClick = { open.value = false })
                    }
                }
            }
        }
        compose.onNodeWithText("普通菜单").performClick()
        compose.onNodeWithText("原版选项").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(false, hasFlight) }
        compose.onNodeWithText("原版选项").assertDoesNotExist()
    }

    @Test fun sliderAndSwitchMotionPreview() {
        val checked = mutableStateOf(false)
        val value = mutableStateOf(.28f)
        render(ThemeMode.Dark, MotionLevel.Standard) {
            val c = HoshinoTheme.colors
            Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("玻璃开关", color = c.text, style = HoshinoTheme.type.headline)
                    Box(Modifier.testTag("motion-switch")) { HSettingsSwitch(checked.value, { checked.value = it }) }
                }
                Text("玻璃滑动条", color = c.text, style = HoshinoTheme.type.headline)
                Box(Modifier.testTag("motion-range")) { HSettingsSlider(value.value, { value.value = it }, 0f..1f) }
            }
        }
        val hasOutput = System.getProperty("hoshino.previewOut") != null
        val slider = compose.onNodeWithTag("motion-range")
        val toggle = compose.onNodeWithTag("motion-switch")
        compose.mainClock.autoAdvance = false
        fun frame(i: Int) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            if (hasOutput) compose.onRoot().captureRoboImage(File(out, "track-motion-%02d.png".format(i)).path)
        }
        try {
            frame(0)
            toggle.performTouchInput { click(center) }
            for (i in 1..17) frame(i)
            slider.performTouchInput { down(Offset(width * .28f, centerY)) }
            for (i in 18..29) {
                slider.performTouchInput { moveTo(Offset(width * (.28f + (i - 17) * .045f), centerY), delayMillis = 16) }
                frame(i)
            }
            slider.performTouchInput { up() }
            for (i in 30..44) frame(i)
            compose.runOnIdle { assertTrue(value.value > .65f); assertTrue(checked.value) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    private fun selectors(mode: ThemeMode, name: String) {
        val chosen = mutableStateOf(false)
        render(mode) {
            val c = HoshinoTheme.colors
            val menu = remember { mutableStateOf(false) }
            val selected = remember { mutableStateOf("全部") }
            val checked = remember { mutableStateOf(true) }
            val value = remember { mutableStateOf(.62f) }
            Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("选择控件", color = c.text, style = HoshinoTheme.type.headline)
                Segmented(listOf("全部", "会话", "文件"), selected.value, { it }, { selected.value = it })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    HSwitch(checked.value, { checked.value = it })
                    HCheckbox(checked.value, { checked.value = it })
                    Box(Modifier.size(1.dp))
                }
                HSlider(value.value, { value.value = it }, 0f..1f)
                Box {
                    HButton("打开菜单", { menu.value = true })
                    HDropdownMenu(menu.value, { menu.value = false }) {
                        HDropdownMenuItem(text = { Text("新建会话", color = c.text) }, onClick = { chosen.value = true; menu.value = false })
                        HDropdownMenuItem(text = { Text("查看设置", color = c.text) }, onClick = { menu.value = false })
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage(File(out, "liquid-02-selectors-$name.png").path)
        compose.onNodeWithText("打开菜单").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("新建会话").assertIsDisplayed()
        captureScreenRoboImage(File(out, "liquid-02-open-menu-$name.png").path)
        compose.onNodeWithText("新建会话").performClick()
        compose.runOnIdle { assertEquals(true, chosen.value) }
    }
}
