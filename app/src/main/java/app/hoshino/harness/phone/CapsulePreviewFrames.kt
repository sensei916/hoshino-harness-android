// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.view.View
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// ---------- preview binding: rendering only while the panel is open ----------

internal fun PhoneCapsule.Host.bindPreview() {
    val d = controller.display.value
    val showing = showingMcp && model.rendering && cardAdded
    mcpPane.show(mcpSource().takeIf { showing })
    val want = !showing && model.rendering && cardAdded && d != null
    if (!want) {
        unbindPreview()
        placeholder.text = if (d == null) "后台屏还没打开（任务开始后出现）" else ""
        return
    }
    if (bound === d && boundShape == d!!.shape.value) return
    unbindPreview()
    bound = d
    boundShape = d!!.shape.value
    placeholder.text = ""
    previewArea.setSource(d.width, d.height)
    if (d.zeroCopy) {
        usingFallback = false
        liveView.visibility = View.VISIBLE
        fallbackView.visibility = View.GONE
        liveSurface?.let { s -> if (!d.attachPreview(s)) useFallback(d) }
    } else useFallback(d)
}

/** The display turned portrait ⇄ landscape: new aspect, new saved size, rebind (the relay may be gone). */
internal fun PhoneCapsule.Host.shapeChanged(d: AgentDisplay) {
    if (bound === d && boundShape != d.shape.value) { unbindPreview(); bindPreview() }
    previewArea.setSource(d.width, d.height)
    // 横竖屏各记各的尺寸。
    if (cardAdded && !gestureOn) applyModeSize()
}

internal fun PhoneCapsule.Host.useFallback(d: AgentDisplay) {
    liveSurface?.let { s -> if (!usingFallback) d.detachPreview(s) }
    usingFallback = true
    liveView.visibility = View.GONE
    fallbackView.visibility = View.VISIBLE
    d.previewWatchers++
    d.previewNow()?.let(::showFrame)
    frameJob?.cancel()
    frameJob = scope.launch { d.frames.collect { b -> if (b != null) showFrame(b) } }
}

internal fun PhoneCapsule.Host.showFrame(b: Bitmap) {
    lastBitmap = b
    fallbackView.setImageBitmap(b)
    applyFallbackMatrix()
}

/** Draws the preview Bitmap into exactly the rectangle the touches are mapped through ([PreviewTransform]). */
internal fun PhoneCapsule.Host.applyFallbackMatrix() {
    val b = lastBitmap ?: return
    val d = controller.display.value ?: return
    if (fallbackView.width <= 0 || fallbackView.height <= 0) return
    val t = PreviewTransform(d.width, d.height, fallbackView.width, fallbackView.height)
    fallbackView.imageMatrix = android.graphics.Matrix().apply { setValues(t.bitmapMatrix(b.width, b.height)) }
}

internal fun PhoneCapsule.Host.unbindPreview() {
    val d = bound ?: return
    frameJob?.cancel(); frameJob = null
    if (usingFallback) d.previewWatchers = (d.previewWatchers - 1).coerceAtLeast(0)
    else liveSurface?.let { d.detachPreview(it) }
    usingFallback = false
    bound = null
    boundShape = null
    lastBitmap = null
    lastFrames = 0; lastFramesAt = 0; lastRate = 0
}
