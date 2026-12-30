package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.phone.GuideOverlay
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w360dp-h800dp-port-320dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TapCursorTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun cursorAndTeachingLayerPassTapsToTheUnderlyingViewExactlyOnce() {
        val display = AgentDisplay(testDisplayShell { _, _ -> false }, 720, 1600, 320)
        val c = PhoneController.of(ui.activity)
        val token = Any()
        var taps = 0
        try {
            ui.setContent {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { taps++ })
                    GuideOverlay(c, display, token, display.generation, true, PreviewZoom.IDENTITY)
                }
            }
            for (i in 0..2) {
                ui.runOnIdle {
                    c.guide.value = GuideScene(8, display.generation, 360, 800, teaching = i == 2, dispatch = i == 1)
                }
                ui.onRoot().performTouchInput { click(center) }
                ui.runOnIdle { assertEquals(i + 1, taps) }
            }
        } finally {
            c.clearGuide()
            display.release()
        }
    }

    @Test fun smallPointerAndCompactMarkersLeaveContentVisible() {
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        val preview = Bitmap.createBitmap(720, 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(preview)
        val clips = listOf(0xfff7f8fa.toInt(), 0xff1c222b.toInt())
        for ((row, bg) in clips.withIndex()) {
            val top = row * 150
            ink.color = bg
            canvas.drawRect(0f, top.toFloat(), 720f, top + 150f, ink)
            for (col in 0..3) {
                val x = col * 180 + 90f
                val y = top + 85f
                ink.color = if (row == 0) 0xff586578.toInt() else 0xffd6dce7.toInt()
                ink.textSize = 20f
                ink.textAlign = Paint.Align.CENTER
                canvas.drawText(listOf("Move", "Tap", "Mark", "Edge")[col], x, top + 29f, ink)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 4f
                canvas.drawRoundRect(x - 43, y - 35, x + 43, y + 35, 18f, 18f, ink)
                canvas.drawLine(x - 16, y, x + 16, y, ink)
                canvas.drawLine(x, y - 16, x, y + 16, ink)
                ink.style = Paint.Style.FILL
                val mark = GuideScene(8, 1, 0, 0, teaching = col == 2, dispatch = col == 1)
                val frame = CursorTrack.Frame(if (col == 3) x + 41 else x, if (col == 3) y + 33 else y,
                    if (col == 1) 0.25f else null, col == 0)
                val viewport = if (col == 3) PxRect(x.toInt() - 43, y.toInt() - 35, 86, 70)
                    else PxRect(col * 180, top, 180, 150)
                mark.paint(canvas, viewport, 3f, frame, false)
            }
        }
        System.getProperty("hoshino.previewOut")?.let { dir ->
            File(dir, "cursor-291.png").outputStream().use { assertTrue(preview.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        assertEquals(Color.WHITE, preview.getPixel(96, 97))
        assertEquals(0xff49e3c5.toInt(), preview.getPixel(276, 97))
        assertEquals(Color.WHITE, preview.getPixel(665, 106))
        assertEquals(0xff586578.toInt(), preview.getPixel(450, 85))
        assertEquals(clips.first(), preview.getPixel(70, 64))
        // A zoomed viewport extends outside the Compose parent. Flip at the visible clip.
        val edge = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888)
        val clipped = Canvas(edge).apply { clipRect(0, 0, 180, 180) }
        GuideScene(8, 1, 0, 0, false).paint(clipped, PxRect(-60, -60, 420, 420), 3f,
            CursorTrack.Frame(178f, 178f, null, false), false)
        assertEquals(Color.WHITE, edge.getPixel(172, 166))
        val image = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        val control = el("e5", "Details", listOf(490, 490, 510, 510)).copy(px = 180, py = 400)
        val shot = ScreenMarkers.draw(image, ScreenSnapshot("id", "test", 360, 800, listOf(control)))
        assertNotSame(image, shot)
        assertEquals(Color.WHITE, shot.getPixel(180, 400))
        assertNotEquals(Color.WHITE, shot.getPixel(180, 384))
        assertEquals(Color.WHITE, image.getPixel(180, 384))
    }

    @Test fun originalFrameSamplerCountsEachChangedCornerPixelOnce() {
        val display = AgentDisplay(testDisplayShell { _, _ -> false }, 360, 800, 320)
        val frame = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        try {
            AgentDisplay::class.java.getDeclaredField("fullFrame").apply { isAccessible = true }.set(display, frame)
            AgentDisplay::class.java.getDeclaredField("hasFrame").apply { isAccessible = true }.setBoolean(display, true)
            for ((x, y) in listOf(0 to 0, 359 to 799)) {
                frame.eraseColor(Color.WHITE)
                val before = display.tapPatch(x, y)!!
                assertEquals(81, before.size)
                frame.setPixel(x, y, Color.BLACK)
                assertFalse(FrameMath.patchDiffers(before, display.tapPatch(x, y)))
                for (i in 0..4) for (j in 0..4)
                    frame.setPixel(if (x == 0) i else x - i, if (y == 0) j else y - j, Color.BLACK)
                assertTrue(FrameMath.patchDiffers(before, display.tapPatch(x, y)))
            }
        } finally { display.release() }
    }
}
