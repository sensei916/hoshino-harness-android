package app.hoshino.harness.ui.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.phone.*
import kotlinx.coroutines.delay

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
    val track = remember(display,shape) { CursorTrack() }
    scene?.let { mark ->
        val tick = remember(mark,zoom) { mutableIntStateOf(0) }
        LaunchedEffect(mark,zoom) {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                val first = withFrameNanos { it }
                do {
                    val delta = withFrameNanos { it } - first
                    tick.intValue++
                } while (delta < 200_000_000L)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            tick.intValue
            mark.draw(drawContext.canvas.nativeCanvas,display,
                PreviewTransform(shape.first,shape.second,size.width.toInt(),size.height.toInt(),zoom),density,track)
        }
    }
    val r by c.control.review.collectAsState()
    val request = r ?: return
    if (request.lease.display != display.displayId || request.lease.generation != generation) return
    var remaining by remember(request) { mutableIntStateOf((request.delayMs / 1000).toInt()) }
    LaunchedEffect(request) {
        withFrameNanos { }
        c.control.displayed(request)
        while (remaining > 0) { delay(1000); remaining-- }
    }
    val deny = { c.control.answer(request,false); Unit }
    AlertDialog(
        onDismissRequest = deny,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (request.delayMs > 0) "确认这组虚拟屏操作" else "确认虚拟屏读取") },
        text = {
            Text("应用  ${request.lease.pkg}\n当前会话 · 第 ${request.lease.turn.number} 轮\n\n${request.summary}\n\n只授权上面列出的内容。离开预览或触碰画面会停止后续操作。",
                Modifier.verticalScroll(rememberScrollState()))
        },
        dismissButton = { TextButton(onClick = deny) { Text("拒绝并停止") } },
        confirmButton = {
            Button(enabled = remaining == 0, onClick = { c.control.answer(request,true) }) {
                Text(if (remaining > 0) "请核对 · ${remaining}s" else "允许一次")
            }
        }
    )
}
