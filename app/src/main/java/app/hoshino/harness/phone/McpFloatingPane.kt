package app.hoshino.harness.phone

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
import kotlin.math.min

/** A suspended card has no connection, frame polling or input ownership. */
internal class McpFloatingPane(context: Context, private val scope: CoroutineScope, private val focusWindow: (Boolean) -> Unit) :
    LinearLayout(context) {
    private var source: McpPreviewSource? = null
    private var token: String? = null
    private var poll: Job? = null
    private var busy = false
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
    private val status = TextView(context).apply { setTextColor(0xFF777777.toInt()); maxLines = 2 }
    private val control = android.widget.Button(context).apply { text = "接管 MCP" }
    private val entry = EditText(context).apply {
        hint = "输入到画面"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE; visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        addView(image, LayoutParams(-1, 0, 1f))
        addView(status, LayoutParams(-1, -2))
        addView(control, LayoutParams(-1, -2))
        addView(entry, LayoutParams(-1, -2))
        control.setOnClickListener { toggle() }
        entry.setOnTouchListener { _, event -> if (event.action == MotionEvent.ACTION_DOWN) focusWindow(true); false }
        entry.setOnEditorActionListener { _, id, _ ->
            if (id != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            val text = entry.text.toString().take(1024)
            if (text.isNotBlank()) send("text", JSONObject().put("text", text)) { entry.text.clear() }
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(entry.windowToken, 0)
            focusWindow(false)
            true
        }
        val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = token != null
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val drawable = image.drawable ?: return false
                val ratio = min(image.width.toFloat() / drawable.intrinsicWidth, image.height.toFloat() / drawable.intrinsicHeight)
                val width = drawable.intrinsicWidth * ratio
                val height = drawable.intrinsicHeight * ratio
                if (width <= 0f || height <= 0f) return false
                val x = (e.x - (image.width - width) / 2) / width
                val y = (e.y - (image.height - height) / 2) / height
                if (x !in 0f..1f || y !in 0f..1f) return false
                send("tap", JSONObject().put("x", x.toDouble()).put("y", y.toDouble()))
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                e1 ?: return false
                val dy = ((e1.y - e2.y) * 2).toInt().coerceIn(-1600, 1600)
                if (dy == 0) return false
                send("scroll", JSONObject().put("dy", dy))
                return true
            }
        })
        image.setOnTouchListener { _, event -> token != null && gestures.onTouchEvent(event) }
    }

    fun show(selected: McpPreviewSource?) {
        if (selected != null && source == selected && poll?.isActive == true) return
        release()
        poll?.cancel()
        source = selected
        image.setImageDrawable(null)
        visibility = if (selected == null) View.GONE else View.VISIBLE
        if (selected == null) return
        control.visibility = if (selected.interactive) View.VISIBLE else View.GONE
        status.text = selected.title
        poll = scope.launch {
            var previous = ""
            while (source == selected) {
                try {
                    val data = McpPreview.request("viewport-frame", selected.request().put("token", token))
                    val frame = data.optJSONObject("frame")
                    val stamp = frame?.toString().orEmpty()
                    if (frame != null && previous != stamp) {
                        previous = stamp
                        val bitmap = withContext(Dispatchers.Default) { McpPreview.decodeImage(frame, 768) }
                        image.setImageBitmap(bitmap)
                        status.text = if (bitmap == null) frame.optString("text").take(280).ifBlank { selected.title } else selected.title
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { status.text = "MCP 画面暂不可用"; release() }
                delay(if (token != null) 700 else 1800)
            }
        }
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
                McpPreview.request("viewport-input", data.put("server", selected.server).put("uri", selected.uri).put("token", lease).put("event", event))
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
        scope.launch { runCatching { McpPreview.request("viewport-release", selected.request().put("token", lease)) } }
    }
}
