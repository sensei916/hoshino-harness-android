package app.hoshino.harness.assistant

import app.hoshino.harness.appearance.NativeViewGlass
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.MainActivity
import app.hoshino.harness.core.AppMedia
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.M2Intents
import app.hoshino.harness.core.SharedTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ScreenAssistantService : VoiceInteractionService()

class ScreenAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = ScreenAssistantSession(this)
}

internal fun cropBounds(imageWidth: Int, imageHeight: Int, startX: Float, startY: Float, endX: Float, endY: Float): Rect? {
    if (imageWidth < 1 || imageHeight < 1) return null
    val left = (min(startX, endX).coerceIn(0f, 1f) * imageWidth).roundToInt()
    val top = (min(startY, endY).coerceIn(0f, 1f) * imageHeight).roundToInt()
    val right = (max(startX, endX).coerceIn(0f, 1f) * imageWidth).roundToInt()
    val bottom = (max(startY, endY).coerceIn(0f, 1f) * imageHeight).roundToInt()
    return Rect(left, top, right, bottom).takeIf { it.width() >= 16 && it.height() >= 16 }
}

private class ScreenAssistantSession(context: Context) : VoiceInteractionSession(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preview: CropPreview
    private lateinit var details: TextView
    private lateinit var screenButton: Button
    private lateinit var backgroundButton: Button
    private var appLabel: String? = null
    private var generation = 0
    private var sending = false

    override fun onCreateContentView(): View {
        fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(12))
            setBackgroundColor(Color.rgb(250, 250, 252))
            val heading = TextView(context).apply { text = "问当前屏幕"; textSize = 21f; setTextColor(Color.rgb(25, 26, 32)) }
            addView(heading)
            details = TextView(context).apply { textSize = 14f; setTextColor(Color.DKGRAY); setPadding(0, dp(6), 0, dp(8)) }
            addView(details)
            preview = CropPreview(context)
            addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(208)))
            screenButton = Button(context).apply { text = "带截图到对话"; setOnClickListener { deliver(includeImage = true, background = false) } }
            addView(screenButton)
            backgroundButton = Button(context).apply { text = "用后台虚拟屏继续"; setOnClickListener { deliver(includeImage = preview.image != null, background = true) } }
            addView(backgroundButton)
            val openChat = Button(context).apply { text = "打开对话"; setOnClickListener { deliver(includeImage = false, background = false) } }
            addView(openChat)
            NativeViewGlass.from(context)?.let { theme ->
                theme.panel(this)
                heading.setTextColor(theme.body)
                details.setTextColor(theme.secondaryText)
                listOf(screenButton, backgroundButton, openChat).forEach(theme::control)
            }
            renderHint()
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        generation++
        sending = false
        appLabel = null
        if (::preview.isInitialized) { preview.reset(); renderHint() }
        super.onShow(args, showFlags)
    }

    override fun onHandleAssist(state: AssistState) {
        if (!state.isFocused) return
        val app = state.assistStructure?.activityComponent?.packageName ?: return
        appLabel = runCatching {
            context.packageManager.getApplicationInfo(app, 0).loadLabel(context.packageManager).toString().trim().take(80)
        }.getOrDefault(app)
        renderHint()
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (::preview.isInitialized) {
            preview.image = screenshot?.takeIf { it.width >= 16 && it.height >= 16 }
            renderHint()
        }
    }

    override fun onHide() {
        generation++
        if (::preview.isInitialized) preview.reset()
        super.onHide()
    }

    override fun onDestroy() {
        scope.cancel()
        if (::preview.isInitialized) preview.reset()
        super.onDestroy()
    }

    private fun renderHint() {
        if (!::preview.isInitialized || !::screenButton.isInitialized) return
        val hasImage = preview.image != null
        preview.visibility = if (hasImage) View.VISIBLE else View.GONE
        screenButton.isEnabled = hasImage && !sending
        backgroundButton.isEnabled = !sending
        val detail = if (hasImage) "拖动圈出区域，也可以直接使用整张截图。截图先作为附件，确认发送后才交给模型。"
            else "系统尚未提供截图。你可以打开对话，或使用后台虚拟屏继续。"
        details.text = listOfNotNull(appLabel, detail).joinToString("\n")
    }

    private fun deliver(includeImage: Boolean, background: Boolean) {
        if (sending) return
        sending = true
        renderHint()
        val image = preview.image.takeIf { includeImage }
        val bounds = preview.selection()
        val request = generation
        val label = appLabel
        scope.launch {
            var attachment: Attachment? = null
            try {
                if (image != null) attachment = withContext(Dispatchers.IO) {
                    val crop = bounds?.let { Bitmap.createBitmap(image, it.left, it.top, it.width(), it.height()) } ?: image
                    val file = AppMedia(context).cameraFile()
                    try {
                        file.outputStream().use { check(crop.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                        Attachment(file.name, "屏幕截图.jpg", AttachmentKind.Image, "${file.length() / 1024} KB")
                    } catch (failure: Exception) {
                        file.delete()
                        throw failure
                    } finally {
                        if (crop !== image) crop.recycle()
                    }
                }
                if (request != generation) {
                    attachment?.let { runCatching { AppMedia(context).resolve(it.id).delete() } }
                    return@launch
                }
                val text = when {
                    background -> "请在后台虚拟屏继续处理${label?.let { "「$it」" } ?: "这项任务"}："
                    attachment != null -> "请看这张截图："
                    label != null -> "我正在看「$label」："
                    else -> ""
                }
                val task = SharedTask(text = text, attachment = attachment, newTask = true)
                M2Intents.pending.value = task
                try {
                    startAssistantActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                } catch (failure: RuntimeException) {
                    M2Intents.pending.compareAndSet(task, null)
                    throw failure
                }
                hide()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                attachment?.let { runCatching { AppMedia(context).resolve(it.id).delete() } }
                if (request == generation) {
                    sending = false
                    renderHint()
                    details.text = "暂时无法打开对话，可以再试一次。"
                }
            }
        }
    }
}

private class CropPreview(context: Context) : View(context) {
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(55, 118, 255); strokeWidth = 4f; style = Paint.Style.STROKE }
    private val shade = Paint().apply { color = 0x45607EF0 }
    private val destination = RectF()
    private val drawnSelection = RectF()
    private var startX = 0f
    private var startY = 0f
    private var endX = 0f
    private var endY = 0f
    var image: Bitmap? = null
        set(value) { field = value; endX = startX; endY = startY; invalidate() }

    init {
        contentDescription = "屏幕截图预览，拖动可圈选区域"
    }

    fun reset() { image = null }
    fun selection(): Rect? = image?.let { cropBounds(it.width, it.height, startX, startY, endX, endY) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = image ?: return
        val scale = min(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
        val dw = bitmap.width * scale
        val dh = bitmap.height * scale
        destination.set((width - dw) / 2, (height - dh) / 2, (width + dw) / 2, (height + dh) / 2)
        canvas.drawBitmap(bitmap, null, destination, imagePaint)
        selection()?.let { bounds ->
            drawnSelection.set(destination.left + bounds.left * scale, destination.top + bounds.top * scale,
                destination.left + bounds.right * scale, destination.top + bounds.bottom * scale)
            canvas.drawRect(drawnSelection, shade)
            canvas.drawRect(drawnSelection, border)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (image == null || destination.isEmpty) return false
        val x = ((event.x - destination.left) / destination.width()).coerceIn(0f, 1f)
        val y = ((event.y - destination.top) / destination.height()).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!destination.contains(event.x, event.y)) return false
                startX = x
                startY = y
                endX = x
                endY = y
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> { endX = x; endY = y }
            MotionEvent.ACTION_CANCEL -> { endX = startX; endY = startY }
            else -> return true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        invalidate()
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
