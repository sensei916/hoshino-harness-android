package app.hoshino.harness.ui.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.hoshino.harness.core.McpPreviewSource
import app.hoshino.harness.phone.McpLiveCanvasView

/** Shares the frame and input protocol with the floating window. */
@Composable
internal fun McpLiveCanvas(source: McpPreviewSource, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    AndroidView(
        factory = { McpLiveCanvasView(it, scope) { } },
        modifier = modifier,
        update = { it.show(source) },
        onRelease = { it.show(null) },
    )
}
