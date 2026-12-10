package app.hoshino.harness.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import app.hoshino.harness.ui.theme.HoshinoTheme

/**
 * Liquid Glass (MIT), 54339a38f2c8df4fd52243ece1e813cc4eeeaa86, glass-dialog.tsx MOTION.
 * Centered pane entrance; Android owns scrim, focus, semantics and dismissal.
 * No pixels or live dialog text are kept after dismissal.
 */
internal object UpstreamDialogEntrance {
    const val durationMs = 600f
    private val stops = floatArrayOf(
        0f, .094f, .303f, .54f, .752f, .914f, 1.02f, 1.076f, 1.094f, 1.089f,
        1.07f, 1.048f, 1.027f, 1.011f, 1f, .993f, .991f, .991f, .993f, .995f, 1f,
    )

    fun scaleAt(ms: Float): Float {
        val pos = (ms / 30f).coerceIn(0f, stops.lastIndex.toFloat())
        val i = pos.toInt().coerceAtMost(stops.lastIndex - 1)
        val t = stops[i] + (stops[i + 1] - stops[i]) * (pos - i)
        return .92f + .08f * t
    }

    // CSS ease-out = cubic-bezier(0, 0, .58, 1). Invert x to preserve wall-clock timing.
    fun alphaAt(ms: Float): Float {
        val p = (ms / 200f).coerceIn(0f, 1f)
        if (p == 0f || p == 1f) return p
        var lo = 0f
        var hi = 1f
        repeat(20) {
            val t = (lo + hi) / 2
            val x = 3f * (1f - t) * t * t * .58f + t * t * t
            if (x < p) lo = t else hi = t
        }
        val t = (lo + hi) / 2f
        return t * t * (3f - 2f * t)
    }
}

@Composable
internal fun Modifier.liquidDialogEnter(): Modifier {
    val motion = HoshinoTheme.motion
    if (!HoshinoTheme.ambientGlass || !motion.enabled) return this
    val elapsed = remember { mutableFloatStateOf(0f) }
    val exit = LocalGlassDialogExit.current
    val token = remember { Any() }
    val bounds = remember { arrayOfNulls<Rect>(1) }
    DisposableEffect(exit, token) {
        exit?.open(token)
        onDispose {
            val r = bounds[0]
            if (r != null) {
                val ms = elapsed.floatValue
                exit?.close(token, r, UpstreamDialogEntrance.scaleAt(ms), UpstreamDialogEntrance.alphaAt(ms))
            }
        }
    }
    LaunchedEffect(motion.durationScale) {
        if (elapsed.floatValue >= UpstreamDialogEntrance.durationMs) return@LaunchedEffect
        var last: Long? = null
        while (elapsed.floatValue < UpstreamDialogEntrance.durationMs) withFrameNanos { now ->
            val ms = (now - (last ?: now)) / 1_000_000f
            last = now
            elapsed.floatValue = (elapsed.floatValue + ms / motion.durationScale)
                .coerceAtMost(UpstreamDialogEntrance.durationMs)
        }
    }
    val unscaled = if (exit != null) onGloballyPositioned { bounds[0] = it.menuScreenRect() } else this
    return unscaled.graphicsLayer {
        val ms = elapsed.floatValue
        val paneScale = UpstreamDialogEntrance.scaleAt(ms)
        scaleX = paneScale
        scaleY = paneScale
        alpha = UpstreamDialogEntrance.alphaAt(ms)
    }
}
