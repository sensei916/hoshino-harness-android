package app.hoshino.harness.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import app.hoshino.harness.appearance.GlassViewLight
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * m2.25 悬浮球本体：一个自己画的圆（抗锯齿 Paint，一次绘制），不再用 GradientDrawable 圆角 + 子视图拼。
 *
 * 根因（m2.23 的「R 角闪」）：球是 38×46 的竖胶囊、窗口与形状一样大、贴着屏幕边放，四个圆角里有两个顶着屏幕边（澎湃 OS
 * 的曲面/圆角屏上看着像缺角）；闲置时整个视图 alpha 到 0.4、再逐帧 updateViewLayout 半藏、按下又瞬间弹回，
 * 文字、小点、底色各自一层叠着变透明——观感就是一闪一闪、边角忽方忽圆。
 * 现在：窗口 = 圆 + 四周 [room] 空边（圆永远不碰窗口边，不会被切出平边），透明度只乘在画笔上（不建离屏层），
 * 圆、字、状态点同一次 onDraw 画完；吸边与贴边只换窗口位置，尺寸不变。
 */
@SuppressLint("ViewConstructor")
class BallView(
    context: Context, private val diameterPx: Int, private val roomPx: Int, fill: Int,
    private val glass: CapsuleGlass? = null,
) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fill
        // 一圈很淡的投影让球在白色页面上也有边界；硬件加速下 setShadowLayer 对普通图形有效（API 28+）。
        setShadowLayer(3f * dp, 0f, 1f * dp, 0x33000000)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 0.75dp 白色 22% 的内描边：深色壁纸 / 深色 App 上球的边界靠它，浅色上几乎看不见。与圆同心、画在圆内，不出圆。 */
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.75f * dp }
    // Observe without intercepting the existing child/button/drag/voice gesture.
    private val optical = GlassViewLight(this) { glass?.lightingEnabled() == true }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        optical.observe(event)
        return super.dispatchTouchEvent(event)
    }
    override fun onDetachedFromWindow() { optical.reset(); super.onDetachedFromWindow() }
    private val lens = CapsuleLens()
    private val discBounds = RectF()
    private val baseFill = fill
    private var label = "H"
    /** m2.26：形变第一帧在同一位置画出同样的字，交接时看不出两样东西。 */
    val labelText: String get() = label
    private var labelSp = 16f
    private var status: Int? = null

    /** 只作用于画笔的不透明度（0..1）：不触发离屏层，圆和字一起淡，不会出现「底先透、字后透」的残影。 */
    var face: Float = 1f
        set(v) { val c = v.coerceIn(0f, 1f); if (c != field) { field = c; invalidate() } }

    init { setLayerType(LAYER_TYPE_NONE, null) }

    override fun hasOverlappingRendering(): Boolean = false

    fun setLabel(value: String, sp: Float) {
        if (value == label && sp == labelSp) return
        label = value; labelSp = sp; invalidate()
    }

    fun setStatus(color: Int?) { if (color != status) { status = color; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        if (face <= 0f) return
        val cx = width / 2f; val cy = height / 2f; val r = diameterPx / 2f
        val a = face
        disc.color = withAlpha(baseFill, a)
        disc.setShadowLayer(3f * dp, 0f, 1f * dp, withAlpha(0x33000000, a))
        canvas.drawCircle(cx, cy, r, disc)
        if (glass?.lightingEnabled() == true) {
            discBounds.set(cx - r, cy - r, cx + r, cy + r)
            lens.draw(canvas, discBounds, r, baseFill, oval = true, alpha = (a * 255).toInt(), aim = optical.aim(canvas, discBounds), rimWidthPx = 6f * dp)
        } else {
            rim.color = withAlpha(0x38FFFFFF, a)
            canvas.drawCircle(cx, cy, r - rim.strokeWidth / 2f, rim)
        }
        text.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, labelSp, resources.displayMetrics)
        text.color = withAlpha(Color.WHITE, a)
        val fm = text.fontMetrics
        val shift = if (status != null) -1.5f * dp else 0f
        canvas.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f + shift, text)
        status?.let { c ->
            dotPaint.color = withAlpha(c, a)
            canvas.drawCircle(cx, cy + r - 8f * dp, 2.5f * dp, dotPaint)
        }
    }

    companion object {
        fun withAlpha(color: Int, f: Float): Int = (((color ushr 24) * f).toInt().coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)
    }
}

/**
 * 画面右下角的缩放把手：一段与画面圆角同心的短弧（iOS 窗口把手式），不再是压在圆角上的蓝色方块 + 「⤡」字符
 * （方块的直角顶在画面圆角里被裁掉一半，是另一处「方角」）。触控区 44dp，弧本身只占角落。
 */
@SuppressLint("ViewConstructor")
class GripView(context: Context, private val cornerPx: Float) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 3.5f * dp; color = 0xD9FFFFFF.toInt()
        setShadowLayer(2f * dp, 0f, 0f, 0x66000000)
    }
    private val oval = RectF()
    override fun onDraw(canvas: Canvas) {
        val inset = 5f * dp
        val r = (cornerPx - inset).coerceAtLeast(6f * dp)
        val right = width - inset; val bottom = height - inset
        oval.set(right - 2 * r, bottom - 2 * r, right, bottom)
        canvas.drawArc(oval, 10f, 70f, false, paint)
    }
}

/** 接管时画面外的一圈提示框：与画面同一个圆角，内缩半个线宽，四角是连续的圆弧（m2.23 是直角矩形描边，被圆角裁成断角）。 */
@SuppressLint("ViewConstructor")
class RingView(context: Context, private val cornerPx: Float, color: Int) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; this.color = color }
    private val rect = RectF()
    override fun onDraw(canvas: Canvas) {
        val h = paint.strokeWidth / 2f
        rect.set(h, h, width - h, height - h)
        canvas.drawRoundRect(rect, cornerPx - h, cornerPx - h, paint)
    }
}

/**
 * 悬浮卡里所有按钮的唯一来源（m2.23 用的是平台默认 [android.widget.Button]：灰底方块、自带阴影和全大写样式，
 * 高度和字号各不相同——「按钮杂乱」的根因）。统一：胶囊、44dp 高、15sp 中粗、左右 16dp 内边距；
 * 主操作实色强调，次操作浅填充，危险操作浅填充 + 红字，文字链接无底。
 */
class CapsuleWidgets(
    private val ctx: Context,
    private val st: CapsuleStyle,
    private val glass: CapsuleGlass = CapsuleGlass(),
) {
    private val dp = ctx.resources.displayMetrics.density
    fun px(v: Int) = (v * dp + 0.5f).toInt()

    enum class Kind { Primary, Secondary, Danger, Link }

    fun pill(text: String, kind: Kind = Kind.Secondary, onClick: () -> Unit): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        minHeight = px(CapsuleStyle.BUTTON_DP); minimumHeight = px(CapsuleStyle.BUTTON_DP)
        setPadding(px(16), 0, px(16), 0)
        isClickable = true; isFocusable = true
        setTextColor(when (kind) { Kind.Primary -> st.onPrimary; Kind.Danger -> st.danger; Kind.Secondary -> st.ink; Kind.Link -> st.accent })
        background = when (kind) {
            Kind.Link -> glass.background(st.fill, px(CapsuleStyle.BUTTON_DP).toFloat(), glassOnly = true)
            else -> glass.background(if (kind == Kind.Primary) st.primary else st.fill, px(CapsuleStyle.BUTTON_DP).toFloat())
        }
        setOnClickListener { onClick() }
    }

    /** 主操作 ⇄ 次操作（例如 接管 ⇄ 交还）换样式而不换控件。 */
    fun restyle(v: TextView, kind: Kind) {
        v.setTextColor(when (kind) { Kind.Primary -> st.onPrimary; Kind.Danger -> st.danger; Kind.Secondary -> st.ink; Kind.Link -> st.accent })
        CapsuleGlass.tint(v.background, if (kind == Kind.Primary) st.primary else st.fill)
    }

    /** 44dp 圆形图标按钮，图标是自己画的（不依赖字符字形，各机型粗细一致）。 */
    fun iconButton(desc: String, glyph: Glyph, filled: Boolean, onClick: () -> Unit): View = GlyphView(ctx, glyph, st.ink2, if (filled) st.fill else 0, glass, st.fill).apply {
        contentDescription = desc; isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    fun caption(text: String = "", color: Int = st.ink2): TextView = TextView(ctx).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(color)
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }

    fun row(gap: Int = CapsuleStyle.GAP_DP, vararg views: View?, weights: Boolean = true): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        views.filterNotNull().forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(if (weights) 0 else -2, px(CapsuleStyle.BUTTON_DP), if (weights) 1f else 0f).apply { if (i > 0) leftMargin = px(gap) })
        }
    }
}

enum class Glyph { Close, More, Screen, Attach, Send, File, CloseSmall }

/** 自绘小图标：✕、⋯、屏幕、添加图片或文件（照片 + 小加号）、发送（↑）、文件、小 ✕。线宽 1.75dp，20dp 见方，居中在 44dp 触控区里。 */
@SuppressLint("ViewConstructor")
class GlyphView(
    context: Context, private val glyph: Glyph, color: Int, private val bg: Int,
    private val glass: CapsuleGlass? = null, private val glassTint: Int = bg,
) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.75f * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = bg }
    private val discBounds = RectF()
    // Observe without intercepting the existing child/button/drag/voice gesture.
    private val optical = GlassViewLight(this) { glass?.lightingEnabled() == true }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        optical.observe(event)
        return super.dispatchTouchEvent(event)
    }
    override fun onDetachedFromWindow() { optical.reset(); super.onDetachedFromWindow() }
    private val lens = if (glass != null) CapsuleLens() else null
    private val r = RectF()
    private val path = android.graphics.Path()
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val radius = minOf(width, height) / 2f
        bgPaint.color = if (glass?.enabled == true) glassTint else bg
        if (bgPaint.color != 0) canvas.drawCircle(cx, cy, radius, bgPaint)
        if (glass?.enabled == true && glassTint != 0) {
            discBounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
            lens?.draw(canvas, discBounds, radius, glassTint, oval = true, aim = optical.aim(canvas, discBounds))
        }
        val s = 10f * dp // 半边长 → 20dp 图标
        when (glyph) {
            Glyph.Close -> { val k = s * 0.62f; canvas.drawLine(cx - k, cy - k, cx + k, cy + k, line); canvas.drawLine(cx - k, cy + k, cx + k, cy - k, line) }
            Glyph.More -> for (i in -1..1) canvas.drawCircle(cx + i * 6f * dp, cy, 1.9f * dp, fillPaint)
            Glyph.Screen -> {
                r.set(cx - s * 0.8f, cy - s * 0.62f, cx + s * 0.8f, cy + s * 0.62f)
                canvas.drawRoundRect(r, 3.5f * dp, 3.5f * dp, line)
                canvas.drawCircle(cx, cy, 2f * dp, fillPaint)
            }
            Glyph.Attach -> {
                // 一张照片（圆角框 + 山 + 太阳），右上角一个小加号：图片或文件都从这里加。
                val l = cx - s * 0.85f; val t = cy - s * 0.55f; val rr = cx + s * 0.55f; val b = cy + s * 0.75f
                r.set(l, t, rr, b)
                canvas.drawRoundRect(r, 3f * dp, 3f * dp, line)
                path.reset(); path.moveTo(l + 2.5f * dp, b - 2.5f * dp); path.lineTo(l + s * 0.55f, cy + s * 0.05f); path.lineTo(l + s * 0.95f, cy + s * 0.42f)
                path.lineTo(l + s * 1.15f, cy + s * 0.25f); path.lineTo(rr - 2.5f * dp, b - 2.5f * dp)
                canvas.drawPath(path, line)
                canvas.drawCircle(cx + s * 0.05f, cy - s * 0.15f, 1.6f * dp, fillPaint)
                val px = cx + s * 0.8f; val py = cy - s * 0.8f; val k = s * 0.32f
                canvas.drawLine(px - k, py, px + k, py, line); canvas.drawLine(px, py - k, px, py + k, line)
            }
            Glyph.Send -> {
                val k = s * 0.62f
                canvas.drawLine(cx, cy + k, cx, cy - k, line)
                canvas.drawLine(cx - k * 0.75f, cy - k * 0.2f, cx, cy - k, line); canvas.drawLine(cx + k * 0.75f, cy - k * 0.2f, cx, cy - k, line)
            }
            Glyph.File -> {
                val l = cx - s * 0.55f; val t = cy - s * 0.75f; val rr = cx + s * 0.55f; val b = cy + s * 0.75f; val f = s * 0.4f
                path.reset(); path.moveTo(l, t + 2f * dp); path.quadTo(l, t, l + 2f * dp, t); path.lineTo(rr - f, t); path.lineTo(rr, t + f)
                path.lineTo(rr, b - 2f * dp); path.quadTo(rr, b, rr - 2f * dp, b); path.lineTo(l + 2f * dp, b); path.quadTo(l, b, l, b - 2f * dp); path.close()
                canvas.drawPath(path, line)
                canvas.drawLine(rr - f, t, rr - f, t + f, line); canvas.drawLine(rr - f, t + f, rr, t + f, line)
            }
            Glyph.CloseSmall -> { val k = s * 0.38f; canvas.drawLine(cx - k, cy - k, cx + k, cy + k, line); canvas.drawLine(cx - k, cy + k, cx + k, cy - k, line) }
        }
    }
}
