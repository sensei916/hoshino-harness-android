package app.hoshino.harness.preview

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.geometry.Rect
import app.hoshino.harness.ui.components.UpstreamMenuFrost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class UpstreamMenuFrostNativeTest {
    @Test fun pinnedGaussianSoftensABoundedOwnedBackdrop() {
        val w = 100
        val h = 48
        val input = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val blue = Color.rgb(18, 94, 241)
        val cream = Color.rgb(255, 231, 164)
        Canvas(input).apply {
            drawColor(blue)
            drawRect(50f, 0f, 100f, 48f, Paint().apply { color = cream })
        }
        val optics = UpstreamMenuFrost(5f, w.toFloat(), h.toFloat())
        optics.forRect(Rect(24f, 0f, 76f, 48f))
        optics.shader.setInputShader("backdrop", BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Only the hosted native test bypasses Canvas' software feature gate. The
        // production callback still requires a real hardware-accelerated Canvas.
        val canvas = object : Canvas(image) { override fun isHardwareAccelerated() = true }
        Canvas::class.java.getMethod("setHwFeaturesInSwModeEnabled", java.lang.Boolean.TYPE).invoke(canvas, true)
        canvas.drawRect(0f, 0f, 100f, 48f, Paint().apply { shader = optics.shader })
        assertEquals(blue, image.getPixel(12, 24))
        assertEquals(cream, image.getPixel(86, 24))
        val left = Color.red(image.getPixel(47, 24))
        val mid = Color.red(image.getPixel(50, 24))
        val right = Color.red(image.getPixel(53, 24))
        assertTrue("Pinched transition should remain a graded mix: $left, $mid, $right",
            left > 18 && left < mid && mid < right && right < 255)
        System.getProperty("hoshino.previewOut")?.let { folder ->
            for ((name, bitmap) in listOf("gaussian-input" to input, "gaussian-frost-output" to image)) {
                File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
