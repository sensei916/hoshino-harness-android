package app.hoshino.harness.appearance

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RuntimeShader
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class LiquidLensNativeTest {
    @Test
    fun androidCompilesAgslAndBindsEveryUniform() {
        val shader = RuntimeShader(LIQUID_AGSL)
        shader.setFloatUniform("uHalf", 156f, 60f)
        shader.setFloatUniform("uUnit", 1f)
        shader.setFloatUniform("uCorners", 60f, 60f, 60f, 60f)
        shader.setFloatUniform("uBevel", 50.4f)
        shader.setFloatUniform("uCoverage", 1f)
        shader.setFloatUniform("uCenterCoverage", .68f)
        shader.setFloatUniform("uBase", .98f, .98f, .99f)
        shader.setFloatUniform("uEdge", .89f, .90f, .91f)
        shader.setFloatUniform("uOptics", .7f, .08f, .36f, .06f)
        shader.setFloatUniform("uLight", .07f, 0f, .13f, 1f)
        shader.setFloatUniform("uTrack", .5f, .29f, .5f, .68f)
        shader.setFloatUniform("uActive", .15f, .41f, .78f, 1f)
        shader.setFloatUniform("uInactive", .66f, .68f, .72f, 1f)
    }

    @Test
    fun neutralFaceTransmitsUnderlyingPixelsAndEdgesRemainDenseThroughoutTravel() {
        val mat = LiquidMaterial.create(0xFF2C2C2E.toInt(), 0xFF1C1D21.toInt(), true, true, false)
        val geometry = LensGeometry(168f, 64f, LensCorners.uniform(22f))
        for (progress in listOf(0f, .01f, .5f, .99f, 1f)) {
            val arbg = Bitmap.createBitmap(168, 64, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(arbg)
            LiquidLens.draw(canvas, geometry, mat, opticalMix = progress)
            val center = arbg.getPixel(84,32) ushr 24
            val edge = arbg.getPixel(3,32) ushr 24
            assertTrue("center alpha at $progress: $center", center in 129..136)
            assertTrue("edge alpha at $progress: $edge", edge >= 240)
            assertTrue(arbg.getPixel(0,0) ushr 24 == 0)
            arbg.recycle()
        }
    }

    @Test
    fun authoredTrackWithReducedFaceAlphaDoesNotStackDuringMotion() {
        val track = LensUnderlay(0xFF0080FF.toInt(), 0xFFCCCCCC.toInt(), split = .5f)
        val mat = LiquidMaterial.create(0x80FFFFFF.toInt(), 0xFFE2E4E9.toInt(), true, false, true, track)
        val frame = Bitmap.createBitmap(168, 64, Bitmap.Config.ARGB_8888)
        LiquidLens.draw(Canvas(frame), LensGeometry(168f,64f,LensCorners.uniform(24f)), mat, opticalMix = .5f)
        assertTrue((frame.getPixel(84,32) ushr 24) in 126..130)
        frame.recycle()
    }

    @Test
    fun softwareCanvasRendersPureBackgroundAndRaisedLens() {
        val image = Bitmap.createBitmap(200, 82, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(0xFFFFFFFF.toInt())
        canvas.translate(12f, 12f)
        LiquidLens.draw(
            canvas,
            LensGeometry(176f, 58f, LensCorners.uniform(29f)),
            LiquidMaterial.create(0xFFF9FAFC.toInt(), 0xFFE2E4E9.toInt(), false, false, true),
        )
        assertTrue(image.getPixel(6, 6) == 0xFFFFFFFF.toInt())
        assertTrue(image.getPixel(14, 14) == 0xFFFFFFFF.toInt())
        assertNotEquals(image.getPixel(100, 40), image.getPixel(13, 40))
        assertNotEquals(0xFFFFFFFF.toInt(), image.getPixel(100, 40))
        image.recycle()
    }
}
