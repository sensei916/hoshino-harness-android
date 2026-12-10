package app.hoshino.harness.phone

import app.hoshino.harness.appearance.NativeViewGlass
import android.content.Context
import android.graphics.Color
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.McpPreview
import app.hoshino.harness.core.McpPreviewSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A suspended card has no connection, frame polling or input ownership. */
internal class McpLiveCanvasView(context: Context, private val scope: CoroutineScope, private val focusWindow: (Boolean) -> Unit) :
    LinearLayout(context) {
    private var source: McpPreviewSource? = null
    private var token: String? = null
    private var poll: Job? = null
    private var busy = false
    private var dragMode = false
    private var revision = -1L
    private var rendered: McpPreview.CanvasImage? = null
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
    private val status = TextView(context).apply { setTextColor(0xFF777777.toInt()); maxLines = 2 }
    private val control = android.widget.Button(context).apply { text = "接管 MCP" }
    private val drag = android.widget.Button(context).apply { text = "滚动"; visibility = View.GONE }
    private val tools = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(control, LayoutParams(0, -2, 1f))
        addView(drag, LayoutParams(-2, -2))
    }
    private val entry = EditText(context).apply {
        hint = "输入到画面"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE; visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        addView(image, LayoutParams(-1, 0, 1f))
        addView(status, LayoutParams(-1, -2))
        addView(tools, LayoutParams(-1, -2))
        addView(entry, LayoutParams(-1, -2))
        NativeViewGlass.from(context)?.let { theme ->
            theme.panel(tools)
            theme.control(control)
            theme.control(drag)
            theme.control(entry)
            status.setTextColor(theme.secondaryText)
        }
        control.setOnClickListener { toggle() }
        drag.setOnClickListener { dragMode = !dragMode; drag.text = if (dragMode) "拖拽" else "滚动" }
        entry.setOnTouchListener { _, event -> if (event.action == MotionEvent.ACTION_DOWN) focusWindow(true); false }
        entry.setOnEditorActionListener { _, id, _ ->
            if (id != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            val text = entry.text.toString().take(1024)
            if (text.isNotBlank()) send("text", JSONObject().put("text", text)) { entry.text.clear() }
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(entry.windowToken, 0)
            focusWindow(false)
            true
        }
        fun position(event: MotionEvent): JSONObject? {
            val frame = rendered ?: return null
            val bounds = PreviewTransform(frame.width, frame.height, image.width, image.height)
            val (x, y) = bounds.toDisplay(event.x, event.y) ?: return null
            return JSONObject().put("x", x.toDouble() / (frame.width - 1).coerceAtLeast(1))
                .put("y", y.toDouble() / (frame.height - 1).coerceAtLeast(1))
                .put("pixelX", x).put("pixelY", y).put("frameWidth", frame.width).put("frameHeight", frame.height)
        }
        val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = token != null
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                send("tap", position(e) ?: return false)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                send("double_tap", position(e) ?: return false)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                position(e)?.let { send("secondary", it) }
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                e1 ?: return false
                val dy = ((e1.y - e2.y) * 2).toInt().coerceIn(-1600, 1600)
                if (dy == 0) return false
                send("scroll", JSONObject().put("dy", dy))
                return true
            }
        })
        image.setOnGenericMotionListener { _, event ->
            if (token == null || event.action != MotionEvent.ACTION_SCROLL) return@setOnGenericMotionListener false
            val dy = (-event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120).toInt().coerceIn(-1600, 1600)
            if (dy == 0) false else { send("scroll", JSONObject().put("dy", dy)); true }
        }
        var dragStart: JSONObject? = null
        image.setOnTouchListener { _, event ->
            if (token == null) return@setOnTouchListener false
            if (!dragMode) return@setOnTouchListener gestures.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> dragStart = position(event)
                MotionEvent.ACTION_UP -> {
                    val start = dragStart
                    val end = position(event)
                    if (start != null && end != null) {
                        send("drag", start.put("endX", end.getDouble("x")).put("endY", end.getDouble("y"))
                            .put("durationMs", event.eventTime - event.downTime))
                    }
                    dragStart = null
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> dragStart = null
            }
            true
        }
    }

    fun show(selected: McpPreviewSource?) {
        if (selected != null && source == selected && poll?.isActive == true) return
        release()
        poll?.cancel()
        source = selected
        revision = -1L
        rendered = null
        image.setImageDrawable(null)
        visibility = if (selected == null) View.GONE else View.VISIBLE
        if (selected == null) return
        control.visibility = if (selected.interactive) View.VISIBLE else View.GONE
        status.text = selected.title
        poll = scope.launch {
            while (source == selected) {
                try {
                    val data = McpPreview.request("viewport-frame", selected.request().put("token", token).put("since", revision).put("watch", true))
                    data.optJSONObject("frame")?.let { render(selected, it, data.optLong("revision", -1)) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { status.text = "MCP 画面暂不可用"; release() }
                delay(if (token != null) 640 else if (selected.tool.isNotEmpty()) 600 else 2_000)
            }
        }
    }

    private suspend fun render(selected: McpPreviewSource, frame: JSONObject, number: Long) {
        val decoded = withContext(Dispatchers.Default) { McpPreview.decodeCanvasImage(frame, 1600) }
        if (source != selected || number >= 0 && revision > number) return
        revision = number
        if (decoded != null) {
            rendered = decoded
            image.setImageBitmap(decoded.bitmap)
        }
        status.text = if (decoded == null) frame.optString("text").take(280).ifBlank { selected.title } else selected.title
    }

    private fun toggle() {
        val selected = source ?: return
        if (token != null) { release(); return }
        if (busy || !selected.interactive) return
        busy = true
        scope.launch {
            try {
                val lease = McpPreview.request("viewport-claim", selected.request()).optString("token").takeIf { it.isNotEmpty() }
                if (lease != null && selected == source) {
                    token = lease
                    control.text = "交还 MCP"
                    entry.visibility = View.VISIBLE
                    drag.visibility = View.VISIBLE
                } else if (lease != null) McpPreview.request("viewport-release", selected.request().put("token", lease))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status.text = "请等当前操作结束后再接管" }
            finally { busy = false }
        }
    }

    private fun send(event: String, data: JSONObject, onDone: () -> Unit = {}) {
        val selected = source ?: return
        val lease = token ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                val reply = McpPreview.request("viewport-input", data.put("server", selected.server).put("uri", selected.uri)
                    .put("tool", selected.tool).put("token", lease).put("event", event))
                if (source != selected || token != lease) return@launch
                reply.optJSONObject("frame")?.let { render(selected, it, reply.optLong("revision", -1)) }
                onDone()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status.text = "操作未确认，请先查看最新画面" }
            finally { busy = false }
        }
    }

    private fun release() {
        val selected = source ?: return
        val lease = token ?: return
        token = null
        entry.clearFocus()
        entry.text.clear()
        entry.visibility = View.GONE
        focusWindow(false)
        control.text = "接管 MCP"
        drag.visibility = View.GONE
        dragMode = false
        drag.text = "滚动"
        scope.launch { runCatching { McpPreview.request("viewport-release", selected.request().put("token", lease)) } }
    }
}
