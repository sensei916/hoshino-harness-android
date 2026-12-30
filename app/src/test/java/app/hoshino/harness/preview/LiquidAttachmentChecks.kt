package app.hoshino.harness.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.hoshino.harness.R
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.chat.Composer
import app.hoshino.harness.ui.chat.ComposerState
import app.hoshino.harness.ui.components.GlassMenuFlight
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.LocalGlassMenuFlight
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDropdownMenuItem
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import java.io.File

internal fun LiquidControlPreviewScreenshots.checkComposerAttachment(theme: ThemeMode, reflow: Boolean = false) {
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

internal fun LiquidControlPreviewScreenshots.scenarioReduceMotionAndRtlKeepTheNativeMenuOpenAndUsable() {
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

internal fun LiquidControlPreviewScreenshots.scenarioOriginalStyleKeepsTheStockPopupRoute() {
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
