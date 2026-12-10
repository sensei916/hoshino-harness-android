package app.hoshino.harness.ui.components

import android.graphics.RectF
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.ActualContentLens
import app.hoshino.harness.appearance.ActualLensTrack
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import kotlin.math.min

internal enum class ThumbOptics { Solid, Soft, Clear, Rich }

/** No sampler in the original theme, reduce-motion, battery saver, or Android 10/11. */
internal fun thumbOptics(mode: MotionLevel, api: Int, powerSave: Boolean): ThumbOptics = when {
    powerSave || mode == MotionLevel.Off || api < 31 -> ThumbOptics.Solid
    api < 33 || mode == MotionLevel.Subtle -> ThumbOptics.Soft
    mode == MotionLevel.Rich -> ThumbOptics.Rich
    else -> ThumbOptics.Clear
}

@Composable
internal fun rememberThumbOptics(active: Boolean): ThumbOptics {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    // Read on a change in gesture state, not on the animation/render clock.
    val saving = remember(power, active) { power?.isPowerSaveMode == true }
    return thumbOptics(HoshinoTheme.motion, Build.VERSION.SDK_INT, saving)
}

/** Exact press and drag from the MD/upstream; Subtle removes the overshoot. */
internal fun liquidThumbPress(mode: MotionLevel): FiniteAnimationSpec<Float> = when (mode) {
    MotionLevel.Off -> snap()
    MotionLevel.Subtle -> spring(dampingRatio = .94f, stiffness = 256f, visibilityThreshold = .002f)
    else -> spring(dampingRatio = .60f, stiffness = 256f, visibilityThreshold = .002f)
}

internal fun liquidThumbFollow(): FiniteAnimationSpec<Float> =
    spring(dampingRatio = .999f, stiffness = 1600f, visibilityThreshold = .002f)

internal val thumbSpectrum = listOf(
    Color(0xFFE5484D), Color(0xFFF76B15), Color(0xFFFFC53D), Color(0xFF30A46C),
    Color(0xFF0090FF), Color(0xFF8E4EC6),
)

private fun spectrum(track: ActualLensTrack): Brush = Brush.linearGradient(
    thumbSpectrum + thumbSpectrum.first(),
    start = Offset(track.left - track.width * track.tint.shift, 0f),
    end = Offset(track.left + track.width * (1f - track.tint.shift), 0f),
    tileMode = TileMode.Repeated,
)

private fun DrawScope.roundTrack(x: Float, y: Float, w: Float, h: Float, color: Color, opacity: Float) {
    if (w <= 0f || h <= 0f) return
    drawRoundRect(color, Offset(x, y - h * .5f), Size(w, h), CornerRadius(min(w,h)*.5f), alpha = opacity)
}

/** The painted vector source, also used in the local software magnifier. No captured view or text. */
internal fun DrawScope.drawThumbTrack(track: ActualLensTrack, opacity: Float = 1f) {
    roundTrack(track.left, track.y, track.width, track.height, Color(track.track), opacity)
    val fill = track.fillWidth
    if (fill > 0f) {
        val xy = Offset(track.fillLeft, track.y - track.height * .5f)
        val size = Size(fill, track.height)
        val corners = CornerRadius(min(fill, track.height) * .5f)
        if (track.tint.kind == 1) drawRoundRect(spectrum(track), xy, size, corners, alpha = opacity)
        else {
            drawRoundRect(Color(track.active), xy, size, corners, alpha = opacity)
            if (track.tint.kind == 2 && track.tint.shimmer >= 0f) {
                val span = track.width * .45f
                val x = track.left - span + track.tint.shimmer * (fill + span * 2f)
                val tint = Color(track.tint.highlight)
                drawRoundRect(
                    Brush.linearGradient(listOf(Color.Transparent, tint, Color.White.copy(alpha = tint.alpha), tint, Color.Transparent),
                        Offset(x,0f), Offset(x+span,0f)),
                    xy, size, corners, alpha = opacity,
                )
            }
        }
    }
    val marks = track.ticks ?: return
    for (i in 0 until marks.count) {
        val x = marks.first + (marks.last - marks.first) * i / (marks.count - 1).coerceAtLeast(1)
        val active = (x - marks.split) * (if (marks.rtl) -1f else 1f) <= .50f
        drawCircle(Color(if (active) marks.active else marks.inactive), marks.radius, Offset(x, track.y), alpha = opacity)
    }
}

private class ThumbScratch {
    val bounds = RectF()
    val clip = Path()
}
private val scratch = ThreadLocal.withInitial(::ThumbScratch)

/**
 * The compact glass never turns opaque at rest; the spring only changes shape and light.
 * No frame clock here. Every ray consumes this widget's own authored track field.
 * The software fallback magnifies its vector track, without claiming GPU edge refraction.
 */
internal fun DrawScope.drawLiquidThumb(
    originalTrack: ActualLensTrack,
    x: Float, y: Float, restW: Float, restH: Float,
    expandedW: Float, expandedH: Float, press: Float, optics: ThumbOptics,
): Boolean {
    if (optics == ThumbOptics.Solid || !press.isFinite() || size.minDimension <= 1f) return false
    val swell = press.coerceIn(0f, 1.12f)
    val amount = swell.coerceAtMost(1f)
    val fullOptics = optics != ThumbOptics.Soft
    val w = (restW + (expandedW-restW)*swell).coerceIn(1f, size.width)
    val h = (restH + (expandedH-restH)*swell).coerceIn(1f, size.height)
    val r = min(w,h)*.5f
    val px = x.coerceIn(w*.5f, size.width-w*.5f)
    val py = y.coerceIn(h*.5f, size.height-h*.5f)
    val sc = scratch.get() ?: return false
    val bounds = sc.bounds
    bounds.set(px - w*.5f, py - h*.5f, px + w*.5f, py + h*.5f)
    val point = Offset(px,py)
    val corner = CornerRadius(r)
    val pos = Offset(bounds.left,bounds.top)
    val dims = Size(w,h)
    val canvas = drawContext.canvas.nativeCanvas
    val stage = originalTrack.copy(clearThumb = true, rich = optics == ThumbOptics.Rich, thumbPressure = amount)
    // Keep the studio lighting fixed while the lens and its sampled track move underneath it.
    val complete = fullOptics && ActualContentLens.drawTrack(canvas, stage, bounds, r, 1f)
    if (!complete) {
        val path = sc.clip
        path.reset()
        path.addRoundRect(RoundRect(Rect(bounds.left,bounds.top,bounds.right,bounds.bottom),corner))
        clipPath(path) {
            drawRect(Color(stage.matte), topLeft = pos, size = dims)
            val gain = if (fullOptics) stage.magnification * (.49f + .51f * amount) else .06f + .045f * amount
            scale(1f+gain, 1f+gain*1.14f, pivot = point) { drawThumbTrack(stage) }
        }
    }

    val dark = Color(stage.matte).let { (it.red + it.green + it.blue) < 1.2f }
    // Retain the compact outline at rest and for the compatibility path. Fade it away
    // as the verified studio bevel takes over; do not paint a second coloured outline.
    val finish = if (complete) 1f - amount else 1f
    if (finish <= .005f) return true
    fun trace(brush: Brush, insetDp: Float, widthDp: Float, strength: Float) {
        val inset = insetDp.dp.toPx()
        if (w <= inset*2f || h <= inset*2f) return
        drawRoundRect(brush, pos + Offset(inset,inset), Size(w-inset*2f,h-inset*2f),
            CornerRadius((r-inset).coerceAtLeast(0f)), alpha = strength, style = Stroke(widthDp.dp.toPx()))
    }
    val rim = Brush.linearGradient(
        if (dark) listOf(Color(0xffe4edf9),Color(0xff8190a5),Color(0xff354358),Color(0xffb1c4d8))
        else listOf(Color(0xff8792a0),Color(0xfff8fbff),Color(0xffa5b0be),Color(0xff606d7e)),
        Offset(bounds.left + w*.17f,bounds.top), Offset(bounds.right-w*.06f,bounds.bottom),
    )
    trace(rim, .53f, 1.02f, ((if (dark) .73f else .68f) + amount * .17f) * finish)
    val gloss = Brush.linearGradient(
        listOf(Color.White.copy(alpha = if (dark) .55f else .93f), Color.Transparent,
            Color.White.copy(alpha = if (dark) .30f else .42f)),
        Offset(bounds.left + w*.10f, bounds.top), Offset(bounds.right-w*.08f, bounds.bottom),
    )
    trace(gloss, 2.15f, if (fullOptics) 1.04f else .80f, (.62f + amount * .30f) * finish)
    return true
}
