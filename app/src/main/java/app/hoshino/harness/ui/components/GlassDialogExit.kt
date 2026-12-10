package app.hoshino.harness.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

internal val LocalGlassDialogExit = staticCompositionLocalOf<GlassDialogExit?> { null }

/**
 * Liquid Glass (MIT), 54339a38f2c8df4fd52243ece1e813cc4eeeaa86.
 * glass-dialog.tsx ending-style: 150 ms cubic-bezier(.23, 1, .32, 1),
 * scale .97, alpha 0. Android drops the native dialog immediately and
 * fades its geometry only. There is no retained text, hit target or screen capture.
 */
internal class GlassDialogExit {
    data class Pose(val owner: Any, val bounds: Rect, val scale: Float, val alpha: Float)
    data class Frame(val bounds: Rect, val scale: Float, val alpha: Float)
    private var owner: Any? = null
    var pose by mutableStateOf<Pose?>(null)
        private set
    var elapsed by mutableFloatStateOf(0f)
        private set

    fun open(token: Any) {
        owner = token
        // Don't leave a closing shell on top of the next immediately opened dialog.
        pose = null
    }

    fun close(token: Any, bounds: Rect, scale: Float, alpha: Float) {
        if (owner !== token) return
        owner = null
        if (alpha <= 0f || bounds.isEmpty) return
        elapsed = 0f
        pose = Pose(token, bounds, scale, alpha)
    }

    fun advance(token: Any, ms: Float) {
        if (pose?.owner !== token) return
        elapsed += ms
        if (elapsed >= durationMs) pose = null
    }

    fun frame(): Frame? {
        val from = pose ?: return null
        val p = eased(elapsed)
        val scale = from.scale + (.97f - from.scale) * p
        val r = from.bounds
        val c = r.center
        val w = r.width * scale / 2
        val h = r.height * scale / 2
        return Frame(Rect(c.x - w, c.y - h, c.x + w, c.y + h), scale, from.alpha * (1f - p))
    }

    companion object {
        const val durationMs = 150f
        // Some native Dialog windows report a decor-local origin until the compositor places
        // the window. A precise in-window size is still valid. If the mount reports the pane
        // flush with the upper edge, resolve the centered-dialog gravity in our own viewport.
        // Keep other measured positions, e.g. a dialog shifted by system insets.
        internal fun resolvePosition(bounds: Rect, viewport: Rect, edgeTolerance: Float): Rect {
            val canCenter = bounds.height <= viewport.height * .84f && bounds.width <= viewport.width
            val localOrigin = bounds.top <= viewport.top + edgeTolerance
                && bounds.center.y < viewport.top + viewport.height * .42f
            if (!canCenter || !localOrigin) return bounds
            return bounds.translate(viewport.center - bounds.center)
        }

        fun eased(ms: Float): Float {
            val progress = (ms / durationMs).coerceIn(0f, 1f)
            if (progress == 0f || progress == 1f) return progress
            var lo = 0f
            var hi = 1f
            repeat(20) {
                val t = (lo + hi) / 2
                val f = 1f - t
                val x = 3 * f * f * t * .23f + 3 * f * t * t * .32f + t * t * t
                if (x < progress) lo = t else hi = t
            }
            val t = (lo + hi) / 2
            val f = 1f - t
            return 1f - f * f * f
        }
    }
}

@Composable
internal fun BoxScope.GlassDialogExitLayer(state: GlassDialogExit, level: Float, viewport: () -> Rect?) {
    val target = state.pose
    if (level <= 0f) {
        if (target != null) LaunchedEffect(target.owner) { state.advance(target.owner, GlassDialogExit.durationMs) }
        return
    }
    if (target != null) LaunchedEffect(target, level) {
        var last: Long? = null
        do {
            withFrameNanos { now ->
                val delta = (now - (last ?: now)) / 1_000_000f
                last = now
                state.advance(target.owner, delta / level)
            }
        } while (state.pose === target)
    }
    // Keep an empty draw layer attached, so the initial exit frame can paint as soon
    // as the native window relinquishes input instead of waiting for a new Canvas.
    val c = HoshinoTheme.colors
    val dark = c.surface.luminance() < .27f
    val material = remember(c.surface, c.isDark, dark) {
        LiquidMaterial.create(c.surface.toArgb(), if (dark) 0xff1c1d21.toInt() else 0xffe2e4e9.toInt(),
            c.isDark, dark, raised = true)
    }
    val light = rememberGlassLightReceiver()
    // Activity draws glass only; native modal input and scrim have already ended.
    Canvas(Modifier.matchParentSize().then(light.modifier)) {
        val screen = viewport() ?: return@Canvas
        val frame = state.frame() ?: return@Canvas
        val positioned = GlassDialogExit.resolvePosition(frame.bounds, screen, 48.dp.toPx())
        val r = positioned.translate(-screen.topLeft)
        val alpha = (frame.alpha * 255).roundToInt().coerceIn(0, 255)
        if (alpha == 0 || !positioned.overlaps(screen)) return@Canvas
        val outline = HoshinoShapes.large.createOutline(
            Size(frame.bounds.width / frame.scale, frame.bounds.height / frame.scale), layoutDirection, this) as? Outline.Rounded
        val radius = outline?.roundRect?.topLeftCornerRadius?.let { min(it.x, it.y) } ?: 0f
        val canvas = drawContext.canvas.nativeCanvas
        // Bind the transient alpha surface to the pane rather than rasterizing the entire window.
        val layer = canvas.saveLayerAlpha(floor(r.left) - 1, floor(r.top) - 1, ceil(r.right) + 1, ceil(r.bottom) + 1, alpha)
        try {
            translate(r.left, r.top) {
                LiquidLens.draw(drawContext.canvas.nativeCanvas,
                    LensGeometry(r.width, r.height, LensCorners.uniform(radius * frame.scale)), material,
                    aim = light.aimAt(r.center.x, r.center.y))
            }
        } finally { canvas.restoreToCount(layer) }
    }
}
