package app.hoshino.harness.ui.components

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.ActualContentLens
import app.hoshino.harness.appearance.ActualLensStage
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlin.math.roundToInt

/** Draw the real segmented track and its one traveling rim before any label is drawn. */
@Composable
internal fun Modifier.selectiveTabRim(
    count: Int,
    selected: Int,
    ltr: Boolean,
    enabled: Boolean,
    trackTone: Color? = null,
    flight: () -> LiquidTabFrame?,
): Modifier {
    val c = HoshinoTheme.colors
    return drawWithCache {
        val slot = size.width / count
        val separator = if (c.isDark) Color(0xff414144) else Color(0xffd7d7de)
        val gutter = 11.dp.toPx()
        val rimWidth = 5.dp.toPx()
        val hairline = (if (c.isDark) Color.White else Color.Black).copy(alpha = if (enabled) .32f else .15f)
        val material = LiquidMaterial.create(
            (trackTone ?: c.fill).copy(alpha = if (enabled) .52f else .28f).toArgb(),
            if (c.isDark) 0xff55565e.toInt() else 0xffd7d9e2.toInt(),
            c.isDark, c.isDark, raised = false,
        ).copy(edgeWidthPx = rimWidth, edgeReflectionGain = 1.28f)
        var tried = false
        var stage: ActualLensStage? = null
        val bounds = RectF()
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            for (i in 1 until count) drawLine(separator, Offset(slot * i, gutter), Offset(slot * i, size.height - gutter), strokeWidth = 1.dp.toPx())
            val f = flight()
            val logicalX = f?.position?.dp?.toPx() ?: slot * selected
            val center = if (ltr) logicalX + slot * .5f else size.width - logicalX - slot * .5f
            val w = (slot * (f?.scaleX ?: 1f) - 2.dp.toPx()).coerceIn(0f, size.width)
            val h = (size.height * (f?.scaleY ?: 1f) - 2.dp.toPx()).coerceIn(0f, size.height)
            if (w < 1f || h < 1f) return@onDrawBehind
            val radius = minOf(w,h) * .5f
            bounds.set(center - w * .5f, (size.height - h) * .5f, center + w * .5f, (size.height + h) * .5f)
            val progress = f?.opticalMix ?: 0f
            if (enabled && canvas.isHardwareAccelerated && progress > .02f && !tried) {
                tried = true
                // No labels are supplied: the bitmap holds the already authored track/divider only.
                stage = ActualLensStage.paint(size.width.roundToInt(), size.height.roundToInt(), (trackTone ?: c.fill).toArgb(), { local ->
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = separator.toArgb(); it.strokeWidth = 1.dp.toPx() }
                    for (i in 1 until count) local.drawLine(slot * i, gutter, slot * i, size.height - gutter, p)
                })
            }
            val live = enabled && progress > .02f && ActualContentLens.draw(canvas, stage, bounds, radius, progress, rimWidthPx = rimWidth, rimReflectionGain = 1.28f)
            if (!live) {
                val saved = canvas.save()
                try {
                    canvas.translate(bounds.left, bounds.top)
                    LiquidLens.draw(canvas, LensGeometry(w, h, LensCorners.uniform(radius)), material)
                } finally { canvas.restoreToCount(saved) }
            }
            drawRoundRect(hairline, Offset(bounds.left, bounds.top), Size(w,h), CornerRadius(radius), style = Stroke(1.dp.toPx()))
        }
    }
}
