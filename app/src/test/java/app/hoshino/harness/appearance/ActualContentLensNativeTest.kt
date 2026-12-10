package app.hoshino.harness.appearance

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class ActualContentLensNativeTest {
    private fun stage(width: Int, height: Int): ActualLensStage = requireNotNull(
        ActualLensStage.paint(width, height, Color.WHITE,
            paintBackdrop = { local ->
                val ink = Paint().apply { color = 0xFF0072DF.toInt() }
                local.drawRect(0f, 80f, width.toFloat(), 84f, ink)
            },
            paintLabels = { local ->
                val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF383048.toInt(); textSize = 32f }
                local.drawText("Details", 220f, 125f, ink)
            },
        ),
    )

    @Test fun publicHardwareDisplayListCanRecordChildShader() {
        val source = stage(600, 240)
        val node = RenderNode("local lens")
        node.setPosition(0, 0, 600, 240)
        val target = node.beginRecording()
        try {
            assertTrue(target.isHardwareAccelerated)
            assertTrue(ActualContentLens.draw(target, source, RectF(105f, 38f, 485f, 178f), 62f, .85f))
        } finally { node.endRecording() }
        assertTrue(node.hasDisplayList())
    }

    @Test fun trackFieldRecordsHardwareWithoutBitmapInputAndCanReturnToLabelInput() {
        val stage = stage(600, 240)
        val node = RenderNode("track lens")
        node.setPosition(0, 0, 600, 240)
        val target = node.beginRecording()
        try {
            val track = ActualLensTrack(Color.WHITE, Color.GRAY, Color.BLUE, 60f, 480f, 60f, 250f, 120f, 28f, .12f)
            assertTrue(ActualContentLens.drawTrack(target, track, RectF(240f, 72f, 360f, 168f), 48f, .95f, rimWidthPx = 13f))
            val realTicks = ActualTrackTicks(7, 60f, 540f, 3f, 260f, Color.WHITE, Color.DKGRAY)
            val clear = track.copy(ticks = realTicks, tint = ActualTrackTint(kind = 1, shift = .2f),
                clearThumb = true, rich = true, magnification = .33f)
            assertTrue(ActualContentLens.drawTrack(target, clear.copy(thumbPressure = 0f),
                RectF(227f, 91f, 285f, 149f), 29f, 1f))
            assertTrue(ActualContentLens.drawTrack(target, clear.copy(thumbPressure = 1f),
                RectF(221f, 72f, 370f, 168f), 48f, 1f, GlassAim.from(12f, -5f, .74f)))
            assertTrue(ActualContentLens.draw(target, stage, RectF(105f, 38f, 485f, 178f), 62f, .85f, rimWidthPx = 13f, rimReflectionGain = 1.28f))
            assertTrue(ActualContentLens.draw(target, stage, RectF(105f, 38f, 485f, 178f), 62f, .85f))
        } finally { node.endRecording() }
        assertTrue(node.hasDisplayList())
    }

    @Test fun sourceSizeIsBoundedAndSoftwareFallsBack() {
        val source = stage(2200, 800)
        assertNotNull(source.labels)
        assertTrue(source.sampleWidth <= 1024)
        assertTrue(source.sampleHeight <= 192)
        val output = Bitmap.createBitmap(600, 240, Bitmap.Config.ARGB_8888)
        try {
            assertFalse(ActualContentLens.draw(Canvas(output), source, RectF(105f, 38f, 485f, 178f), 62f, .85f))
        } finally { output.recycle() }
    }
}
