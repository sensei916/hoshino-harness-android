package app.hoshino.harness.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.hoshino.harness.R
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.chat.Composer
import app.hoshino.harness.ui.chat.ComposerState
import app.hoshino.harness.ui.components.GlassMenuFlight
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.LocalGlassMenuFlight
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Native test only: its portrait backdrop is authored here, never read by app rendering code. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class TransparentFloatingMenuNativeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun attachmentMenuTransmitsActualUnderlayOnWhite() = verify(ThemeMode.Light)
    @Test fun attachmentMenuTransmitsActualUnderlayOnBlack() = verify(ThemeMode.Dark)

    private val cobalt = Color(0xff1656c7)
    private val paper = Color.White

    @OptIn(ExperimentalRoborazziApi::class)
    private fun verify(theme: ThemeMode) {
        val tone = if (theme == ThemeMode.Dark) "dark" else "light"
        val out = System.getProperty("hoshino.previewOut")?.let { File(it) }
            ?: File(compose.activity.cacheDir, "transparent-menu-fixture")
        out.mkdirs()
        System.setProperty("roborazzi.test.record", "true")
        val chosen = mutableListOf<AttachmentKind>()
        var flight: GlassMenuFlight? = null
        var labelInk = 0
        compose.setContent {
            HoshinoTheme(mode = theme, style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                GlassMenuFlightHost {
                    val host = LocalGlassMenuFlight.current
                    val ink = HoshinoTheme.colors.text.toArgb()
                    val matte = HoshinoTheme.colors.bg
                    SideEffect { flight = host; labelInk = ink }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        Canvas(Modifier.fillMaxSize()) {
                            // A real fixed split directly behind the open pane. The right slot
                            // deliberately uses white, the hardest ground for white lettering in dark appearance.
                            drawRect(matte)
                            val top = size.height * .60f
                            val yExtent = size.height * .32f
                            drawRect(paper, Offset(0f, top), Size(size.width, yExtent))
                            drawRect(cobalt, Offset(0f, top), Size(101.dp.toPx(), yExtent))
                        }
                        Box(Modifier.padding(start = 14.dp, end = 14.dp, top = 34.dp, bottom = 34.dp)) {
                            Composer(value = TextFieldValue("这是本地合成测试"), onValueChange = {},
                                state = ComposerState(), running = false, queued = emptyList(),
                                presets = emptyList(), tier = PermissionTier.WorkspaceWrite,
                                modelLabel = "测试模型", contextFraction = .24f,
                                slashCommands = emptyList(), fileSuggestions = emptyList(), onFileQuery = {},
                                onSend = {}, onStop = {}, onSteer = {}, onRemoveQueued = {},
                                onAddAttachment = { chosen += it }, onRemoveAttachment = {}, onPickPreset = {},
                                onTogglePlan = {}, onManagePresets = {}, onOpenTier = {},
                                onOpenModel = {}, onOpenContext = {}, onSlash = {})
                        }
                    }
                }
            }
        }
        fun shot(part: String): Bitmap {
            val file = File(out, "transparent-composer-$tone-$part.png")
            captureScreenRoboImage(file.path)
            val bytes = file.readBytes()
            return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        }
        compose.waitForIdle()
        val before = shot("before")
        val fileOption = compose.onNodeWithText(compose.activity.getString(R.string.attach_file))
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.attach_add))
                .assertIsDisplayed().performClick()
            repeat(44) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            val pane = compose.runOnIdle {
                val f = requireNotNull(flight)
                assertTrue("only the real opted-in attachment pane is ready", f.inputReady)
                requireNotNull(f.pose).pane
            }
            fileOption.assertIsDisplayed().assertIsEnabled()
            val open = shot("open")
            try { assertTransmitsUnderlay(before, open, pane, labelInk, tone) }
            finally { open.recycle() }
            fileOption.performClick()
            repeat(8) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            fileOption.assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf(AttachmentKind.File), chosen) }
        } finally {
            before.recycle()
            compose.mainClock.autoAdvance = true
        }
    }

    private fun assertTransmitsUnderlay(before: Bitmap, after: Bitmap, pane: Rect, ink: Int, tone: String) {
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        val cobaltInt = cobalt.toArgb()
        val paperInt = paper.toArgb()
        val cobaltSeen = HashMap<Int, Int>()
        val paperSeen = HashMap<Int, Int>()
        var glyphPixels = 0
        val l = (pane.left + pane.width * .12f).roundToInt().coerceIn(0, before.width - 1)
        val r = (pane.right - pane.width * .10f).roundToInt().coerceIn(l + 1, before.width)
        val top = (pane.top + pane.height * .15f).roundToInt().coerceIn(0, before.height - 1)
        val end = (pane.bottom - pane.height * .16f).roundToInt().coerceIn(top + 1, before.height)
        // Match each output pixel to its own exact baseline color. Ignore ink and
        // uncommon AA/rim pixels by taking the modal face color in each group.
        for (y in top until end) for (x in l until r) {
            val group = when (before.getPixel(x, y)) {
                cobaltInt -> cobaltSeen
                paperInt -> paperSeen
                else -> continue
            }
            val value = after.getPixel(x, y)
            group[value] = (group[value] ?: 0) + 1
            if (distance(value, ink) <= 20) glyphPixels++
        }
        fun mode(samples: Map<Int, Int>): Int {
            val best = requireNotNull(samples.maxByOrNull { it.value }) { "pane must actually overlap both authored strips" }
            assertTrue("there is a large clean color patch on each side of the native menu", best.value >= 600)
            return best.key
        }
        val throughBlue = mode(cobaltSeen)
        val throughPaper = mode(paperSeen)
        val transmission = distance(throughBlue, throughPaper).toDouble() / distance(cobaltInt, paperInt)
        val measuredContrast = min(contrast(ink, throughBlue), contrast(ink, throughPaper))
        println("$tone: underlying color difference transmitted at ${"%.2f".format(transmission)}; label contrast ${"%.2f".format(measuredContrast)}:1; " +
            "observed pane colors #${Integer.toHexString(throughBlue)} / #${Integer.toHexString(throughPaper)}")
        assertTrue("a real seam remains visible, but the popup still dims its background", transmission in 0.24..0.70)
        assertTrue("normal primary text must be readable over both painted regions", measuredContrast >= 4.5)
        assertTrue("the native popup actually drew the primary label ink", glyphPixels > 18)
        val outside = (pane.right + 75f).roundToInt().coerceIn(0, before.width - 1)
        val y = pane.center.y.roundToInt().coerceIn(0, before.height - 1)
        assertEquals("opening the pane must not recolor unrelated screen pixels", before.getPixel(outside, y), after.getPixel(outside, y))
    }

    private fun distance(a: Int, b: Int): Int =
        abs(((a ushr 16) and 255) - ((b ushr 16) and 255)) +
            abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) + abs((a and 255) - (b and 255))

    private fun contrast(a: Int, b: Int): Double {
        fun luma(pixel: Int): Double {
            fun est(shift: Int): Double {
                val s = ((pixel ushr shift) and 255) / 255.0
                return if (s <= .04045) s / 12.92 else ((s + .055) / 1.055).pow(2.4)
            }
            return .2126 * est(16) + .7152 * est(8) + .0722 * est(0)
        }
        val x = luma(a)
        val y = luma(b)
        return (max(x, y) + .05) / (min(x, y) + .05)
    }
}
