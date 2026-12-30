package app.hoshino.harness.ui.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.phone.*

/**
 * Drawing only. The preview underneath owns all pointer input, including at the cursor tip.
 */
@Composable
internal fun GuideOverlay(c: PhoneController, display: AgentDisplay, token: Any, generation: Long, frameReady: Boolean, zoom: PreviewZoom) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val shape by display.shape.collectAsState()
    val scene by c.guide.collectAsState()
    if (state != Lifecycle.State.RESUMED) return
    DisposableEffect(token) {
        c.mountPreview(token, display, generation)
        onDispose { c.unmountPreview(token, display, generation) }
    }
    SideEffect { c.previewFrame(token, display, generation, frameReady) }
    if (!frameReady) return
    val track = remember(display, shape) { CursorTrack() }
    scene?.let { mark ->
        val tick = remember(mark, zoom) { mutableIntStateOf(0) }
        LaunchedEffect(mark, zoom) {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                val first = withFrameNanos { it }
                do {
                    val delta = withFrameNanos { it } - first
                    tick.intValue++
                } while (delta < if (mark.dispatch) 130_000_000L else 190_000_000L)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            tick.intValue
            mark.draw(
                drawContext.canvas.nativeCanvas,
                display,
                PreviewTransform(shape.first, shape.second, size.width.toInt(), size.height.toInt(), zoom),
                density,
                track,
            )
        }
    }
}
