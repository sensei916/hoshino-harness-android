package app.hoshino.harness.browser

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.PixelCopy
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A private 160-dpi presentation keeps rAF and pointer handling live without screen capture permission. */
internal class PreviewSurface(private val context: Context, w: Int, h: Int) {
    private val main = Handler(Looper.getMainLooper())
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var width = 0
    private var height = 0
    val web: WebView
    private val outer: FrameLayout

    private fun reader(w: Int, h: Int): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ source -> runCatching { source.acquireLatestImage()?.close() } }, main)
        }

    init {
        try {
            val frames = reader(w, h)
            reader = frames
            val manager = context.getSystemService(DisplayManager::class.java)
            val lane = checkNotNull(manager.createVirtualDisplay(
                "Hoshino Web Studio", w, h, 160, frames.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
            ))
            display = lane
            val window = Presentation(context, lane.display)
            presentation = window
            outer = FrameLayout(window.context)
            web = WebView(window.context)
            outer.addView(web, FrameLayout.LayoutParams(-1, -1))
            window.setContentView(outer)
            window.show()
            window.window?.setLayout(w, h)
            layout(w, h)
        } catch (failure: Throwable) {
            destroy()
            throw failure
        }
    }

    private fun layout(w: Int, h: Int) {
        width = w
        height = h
        outer.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        outer.layout(0, 0, w, h)
    }

    fun resize(w: Int, h: Int) {
        if (width == w && height == h) return
        val old = reader
        val next = reader(w, h)
        reader = next
        try {
            display?.resize(w, h, 160)
            display?.surface = next.surface
            presentation?.window?.setLayout(w, h)
            layout(w, h)
        } finally { old?.close() }
    }

    suspend fun frame() {
        withTimeoutOrNull(170) {
            suspendCancellableCoroutine { cont ->
                web.postOnAnimation { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    suspend fun jpeg(): String {
        val scale = minOf(1f, 1280f / maxOf(width, height))
        val bitmap = Bitmap.createBitmap((width * scale).toInt(), (height * scale).toInt(), Bitmap.Config.ARGB_8888)
        val done = CompletableDeferred<Boolean>()
        val window = presentation?.window
        try {
            if (window == null || runCatching {
                    PixelCopy.request(window, bitmap, { done.complete(it == PixelCopy.SUCCESS) }, main)
                }.isFailure
            ) done.complete(false)
            if (!done.await()) {
                val canvas = Canvas(bitmap)
                canvas.scale(scale, scale)
                web.draw(canvas)
            }
            return withContext(Dispatchers.Default) {
                val out = ByteArrayOutputStream()
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 72, out))
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            if (done.isCompleted) bitmap.recycle()
            else done.invokeOnCompletion { bitmap.recycle() }
        }
    }

    fun destroy() {
        runCatching { presentation?.dismiss() }
        runCatching { display?.release() }
        runCatching { reader?.close() }
        presentation = null
        display = null
        reader = null
    }
}
