package app.hoshino.harness.ui.components

import android.graphics.RectF
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.ActualContentLens
import app.hoshino.harness.appearance.ActualLensStage
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlin.math.roundToInt

/**
 * Only the current control's own measured and shaped labels are sampled. The labels are
 * normally drawn by their native composables; the optical pass is drawn above them only
 * during travel/press. No view-tree or window capture and no hit/semantics modifier.
 */
@Composable
internal fun Modifier.actualTabContent(
    layouts: Map<Int, TextLayoutResult>,
    count: Int,
    selectedIndex: Int,
    isLtr: Boolean,
    enabled: Boolean,
    flight: () -> LiquidTabFrame?,
): Modifier {
    if (!HoshinoTheme.ambientGlass || !enabled || count < 1 || Build.VERSION.SDK_INT < 33) return this
    val c = HoshinoTheme.colors
    val light = rememberGlassLightReceiver()
    return then(light.modifier).drawWithCache {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        val slot = if (count > 0) size.width / count else size.width
        val gutter = 6.dp.toPx()
        val groupRadius = minOf(size.width, size.height) * .5f
        // A changed TextLayoutResult, size, active state or palette invalidates the local stage.
        val shapedLabels = (0 until count).map { layouts[it] }
        var stage: ActualLensStage? = null
        var attempted = false
        val bounds = RectF()
        onDrawWithContent {
            drawContent()
            val frame = flight() ?: return@onDrawWithContent
            val progress = frame.opticalMix
            val canvas = drawContext.canvas.nativeCanvas
            if (progress <= .015f || !canvas.isHardwareAccelerated || width < 1 || height < 1 ||
                shapedLabels.any { it == null }
            ) return@onDrawWithContent
            if (!attempted) {
                attempted = true
                val matte = (if (c.isDark) Color.Black else Color.White).toArgb()
                val track = LiquidMaterial.create(c.fill.toArgb(),
                    if (c.isDark) 0xFF1C1D21.toInt() else 0xFFE2E4E9.toInt(),
                    pageDark = c.isDark, darkFace = c.isDark, raised = false)
                stage = runCatching {
                    ActualLensStage.paint(
                        width, height, matte,
                        paintBackdrop = { local ->
                            LiquidLens.draw(local, LensGeometry(size.width, size.height, LensCorners.uniform(groupRadius)), track)
                        },
                        paintLabels = { local ->
                            val comp = ComposeCanvas(local)
                            shapedLabels.forEachIndexed { i, result ->
                                if (result == null) return@forEachIndexed
                                val textColor = if (i == selectedIndex) c.text else c.text2
                                val physical = if (isLtr) i else count - i - 1
                                val origin = physical * slot
                                val saved = local.save()
                                try {
                                    local.clipRect(origin + gutter, 0f, origin + slot - gutter, size.height)
                                    local.translate(
                                        origin + (slot - result.size.width) / 2f,
                                        (size.height - result.size.height) / 2f,
                                    )
                                    result.multiParagraph.paint(comp, color = textColor)
                                } finally { local.restoreToCount(saved) }
                            }
                        },
                    )
                }.getOrNull()
            }
            val source = stage ?: return@onDrawWithContent
            val logicalX = frame.position.dp.toPx()
            val x = if (isLtr) logicalX else size.width - slot - logicalX
            val centerX = x + slot * .5f
            val halfW = slot * frame.scaleX * .5f
            val halfH = size.height * frame.scaleY * .5f
            bounds.set(centerX - halfW, size.height * .5f - halfH, centerX + halfW, size.height * .5f + halfH)
            ActualContentLens.draw(canvas, source, bounds, minOf(halfW,halfH), progress, light.aimAt(centerX, size.height * .5f))
        }
    }
}
