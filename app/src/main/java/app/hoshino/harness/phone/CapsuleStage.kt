package app.hoshino.harness.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import app.hoshino.harness.appearance.GlassViewLight
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * m2.26 悬浮卡的「外形」：一个铺满舞台的视图，自己画出当前形状（球 → 卡片形变中的任一刻，或静止时的卡片），
 * 并用同一个 outline 同时决定 形状 / 裁剪 / 阴影（m2.25 的「单一轮廓」原则不变）。卡片内容是它的子视图（无底色），
 * 被这个轮廓裁剪。形变、拖动、缩放时只改轮廓（RenderNode 属性）、子视图位移和布局尺寸，永不逐帧 updateViewLayout。
 */
@SuppressLint("ViewConstructor")
class CapsuleShell(
    context: Context, private val st: CapsuleStyle, private val glass: CapsuleGlass? = null,
) : FrameLayout(context) {
    private val dp = context.resources.displayMetrics.density
    /** 当前形状（本视图坐标）。 */
    var shape: Box = Box(0f, 0f, 0f, 0f); private set
    var radius: Float = 0f; private set
    private var fillColor: Int = st.card
    private var label: String? = null
    private var labelAlpha = 0f
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Observe without intercepting the existing child/button/drag/voice gesture.
    private val optical = GlassViewLight(this) { glass?.lightingEnabled() == true }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        optical.observe(event)
        return super.dispatchTouchEvent(event)
    }
    override fun onDetachedFromWindow() { optical.reset(); super.onDetachedFromWindow() }
    private val lens = CapsuleLens()
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = maxOf(1f, dp / 2f) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val rect = RectF()
    private val clip = Path()

    init {
        setWillNotDraw(false)
        clipChildren = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                // 整数像素：硬件裁剪只支持 rect / roundRect，取整的 1px 抖动在 120Hz 下看不出来。
                o.setRoundRect(shape.l.roundToInt(), shape.t.roundToInt(), shape.r.roundToInt(), shape.b.roundToInt(), radius)
                // 阴影强度跟着底色的不透明度（形变起点是半透明的球色）。
                o.alpha = ((fillColor ushr 24) and 0xFF) / 255f
            }
        }
        clipToOutline = true
        if (st.shadow != 0) { elevation = 10f * dp; outlineAmbientShadowColor = st.shadow; outlineSpotShadowColor = st.shadow }
    }

    /** 设定形状（形变每帧调用）：只失效轮廓与本视图绘制，不重新布局。 */
    fun setShape(b: Box, r: Float, fill: Int = st.card, label: String? = null, labelAlpha: Float = 0f) {
        if (b == shape && r == radius && fill == fillColor && labelAlpha == this.labelAlpha && label == this.label) return
        shape = b; radius = r; fillColor = fill; this.label = label; this.labelAlpha = labelAlpha
        invalidateOutline(); invalidate()
    }

    override fun hasOverlappingRendering(): Boolean = true

    override fun dispatchDraw(canvas: Canvas) {
        if (shape.w <= 0f || shape.h <= 0f) return
        rect.set(shape.l, shape.t, shape.r, shape.b)
        // 软件画布（截图）不执行 outline 裁剪：只有这时补一次 clipPath；硬件加速下只靠 outline 裁一次。
        val save = if (!canvas.isHardwareAccelerated) canvas.save().also { clip.reset(); clip.addRoundRect(rect, radius, radius, Path.Direction.CW); canvas.clipPath(clip) } else -1
        val glassActive = glass?.lightingEnabled() == true
        // Keep the existing readable matte even during the ball-to-panel morph.
        // The lens draws its own perimeter; it never samples the live viewport or body.
        val color = fillColor
        fillPaint.color = color
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        if (glassActive) lens.draw(canvas, rect, radius, color, oval = false, alpha = color ushr 24, aim = optical.aim(canvas, rect), rimWidthPx = 6f * dp)
        super.dispatchDraw(canvas)
        // 一圈极淡描边，画在形状内侧（半线宽内缩），与轮廓同心，不会被裁成半条。
        val h = strokePaint.strokeWidth / 2f
        strokePaint.color = st.stroke
        rect.set(shape.l + h, shape.t + h, shape.r - h, shape.b - h)
        canvas.drawRoundRect(rect, (radius - h).coerceAtLeast(0f), (radius - h).coerceAtLeast(0f), strokePaint)
        val text = label
        if (text != null && labelAlpha > 0f) {
            textPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, BallFace.textSp(text), resources.displayMetrics)
            textPaint.color = BallView.withAlpha(0xFFFFFFFF.toInt(), labelAlpha)
            val fm = textPaint.fontMetrics
            canvas.drawText(text, shape.cx, shape.cy - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        if (save >= 0) canvas.restoreToCount(save)
    }
}

/**
 * 卡片内容列：给定的高度（用户缩放出来的）不够放下其余内容 + 中间区最小高度时，自己长高（最多 [maxHeight]），
 * 所以无论缩多小，标题、控制行、输入框、按钮都不会被截断；多出来的高度全给中间区（对话 / 画面）。
 */
class CardColumn(context: Context) : LinearLayout(context) {
    var body: View? = null
    var minBody: Int = 0
    var maxHeight: Int = Int.MAX_VALUE
    /** 长到 [maxHeight] 还放不下时，可以被压矮、自己滚动的那块（「更多」）。 */
    var squeeze: CappedScroll? = null

    init { orientation = VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sq = squeeze
        sq?.cap = Int.MAX_VALUE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val b = body ?: return
        if (b.visibility != VISIBLE || MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) return
        if (b.measuredHeight >= minBody) return
        // 其余内容（量过一次）+ 中间区最小高度 = 需要的高度；中间区被挤成 0 时 LinearLayout 不告诉我们溢出多少，所以自己加。
        var others = paddingTop + paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            others += lp.topMargin + lp.bottomMargin + if (c === b) 0 else c.measuredHeight
        }
        val given = MeasureSpec.getSize(heightMeasureSpec)
        val need = others + minBody
        val h = need.coerceAtMost(maxHeight).coerceAtLeast(given)
        // 顶到最高还不够：把「更多」压矮（它自己滚动），中间区保住最小高度。
        val over = need - h
        if (over > 0 && sq != null && sq.visibility == VISIBLE) sq.cap = (sq.measuredHeight - over).coerceAtLeast(sq.minCap)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }
}

/** 高度可被父级封顶的滚动区（「更多」）：封顶时内容在里面滚动，不把下面的输入行挤出卡片。 */
class CappedScroll(context: Context) : android.widget.ScrollView(context) {
    var cap: Int = Int.MAX_VALUE
    var minCap: Int = 0
    init { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength((16 * resources.displayMetrics.density).toInt()) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (cap == Int.MAX_VALUE) { super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)); return }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
    }
}

/** 画面区：把唯一的子视图（虚拟屏画面）按源画面宽高比放到最大并居中；卡片怎么缩放，画面都自适应、不变形。 */
class AspectBox(context: Context) : FrameLayout(context) {
    var sourceW: Int = 9
    var sourceH: Int = 20
        private set

    fun setSource(w: Int, h: Int) { if (w > 0 && h > 0 && (w != sourceW || h != sourceH)) { sourceW = w; sourceH = h; requestLayout() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val aw = MeasureSpec.getSize(widthMeasureSpec); val ah = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(aw, ah)
        val (w, h) = fit(aw, ah, sourceW, sourceH)
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val x = (width - c.measuredWidth) / 2; val y = (height - c.measuredHeight) / 2
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }

    companion object {
        /** 在 aw×ah 里放下 sw:sh 的最大矩形。 */
        fun fit(aw: Int, ah: Int, sw: Int, sh: Int): Pair<Int, Int> {
            if (aw <= 0 || ah <= 0 || sw <= 0 || sh <= 0) return 0 to 0
            return if (aw.toLong() * sh <= ah.toLong() * sw) aw to (aw.toLong() * sh / sw).toInt() else (ah.toLong() * sw / sh).toInt() to ah
        }
    }
}

/**
 * 卡片窗口的根：分发触摸前先看手势归属——
 *  - 按在卡片四个角的把手区（角点内 22dp、外 14dp）→ 缩放（对角固定）；
 *  - 第二根手指落下 → 取消子视图手势，双指捏合缩放；
 *  - 按在卡片外的透明区 → [Listener.onOutside]（与 ACTION_OUTSIDE 同一个出口：点外部收起）。
 * 子视图（画面、输入框、滚动区）里的 requestDisallowInterceptTouchEvent 拦不住这里：判断在 dispatchTouchEvent 最前面。
 */
@SuppressLint("ViewConstructor")
class CapsuleStageRoot(context: Context) : FrameLayout(context) {
    interface Listener {
        /** 卡片外框（本视图坐标），没有时（形变中、隐藏）返回 null：不拦任何手势。 */
        fun cardBox(): Box?
        fun onResizeStart(corner: CapsuleSize.Corner)
        fun onResize(dx: Float, dy: Float)
        fun onPinchStart()
        fun onPinch(scale: Float)
        fun onResizeEnd()
        fun onOutside()
    }

    var listener: Listener? = null
    private val dp = context.resources.displayMetrics.density
    private enum class Gesture { None, Children, Corner, Pinch, Outside }
    private var gesture = Gesture.None
    private var downX = 0f; private var downY = 0f
    private var span0 = 0f

    init { clipChildren = false; clipToPadding = false }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val l = listener ?: return super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { l.onOutside(); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val box = l.cardBox()
                downX = e.rawX; downY = e.rawY
                val corner = box?.let { CapsuleSize.cornerAt(it, e.x, e.y, CORNER_IN_DP * dp, CORNER_OUT_DP * dp) }
                gesture = when {
                    box == null -> Gesture.Children
                    corner != null -> { l.onResizeStart(corner); Gesture.Corner }
                    !box.contains(e.x, e.y) -> Gesture.Outside
                    else -> Gesture.Children
                }
                if (gesture == Gesture.Children) return super.dispatchTouchEvent(e)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (gesture == Gesture.Children && e.pointerCount == 2 && l.cardBox() != null) {
                // 第二根手指：子视图的手势作废（发一个 CANCEL），之后都是捏合。
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel); cancel.recycle()
                span0 = span(e).coerceAtLeast(1f)
                gesture = Gesture.Pinch
                l.onPinchStart()
                return true
            }
        }
        return when (gesture) {
            Gesture.Corner -> {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> l.onResize(e.rawX - downX, e.rawY - downY)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { gesture = Gesture.None; l.onResizeEnd() }
                }
                true
            }
            Gesture.Pinch -> {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> if (e.pointerCount >= 2) l.onPinch(span(e) / span0)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { gesture = Gesture.None; l.onResizeEnd() }
                }
                true
            }
            Gesture.Outside -> {
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    gesture = Gesture.None
                    if (hypot(e.rawX - downX, e.rawY - downY) < 24 * dp) l.onOutside()
                } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) gesture = Gesture.None
                true
            }
            else -> super.dispatchTouchEvent(e).also { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) gesture = Gesture.None }
        }
    }

    private fun span(e: MotionEvent): Float = if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    companion object {
        const val CORNER_IN_DP = 22f
        const val CORNER_OUT_DP = 14f
    }
}

/** 四角把手：四段与卡片圆角同心的短弧，只在拖动 / 捏合时显出来（平时看不见，角落仍然可拖），不加任何常驻杂物。 */
@SuppressLint("ViewConstructor")
class CornerGrips(context: Context, private val cornerPx: Float, color: Int) : View(context) {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 4f * dp; this.color = color }
    private val oval = RectF()
    var active: CapsuleSize.Corner? = null
        set(v) { field = v; invalidate() }
    var all: Boolean = false
        set(v) { field = v; invalidate() }

    init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        if (active == null && !all) return
        val inset = 5f * dp
        val r = (cornerPx - inset).coerceAtLeast(6f * dp)
        for (c in CapsuleSize.Corner.entries) {
            if (!all && c != active) continue
            paint.alpha = if (c == active) 255 else 110
            val left = c == CapsuleSize.Corner.TopLeft || c == CapsuleSize.Corner.BottomLeft
            val top = c == CapsuleSize.Corner.TopLeft || c == CapsuleSize.Corner.TopRight
            val x0 = if (left) inset else width - inset - 2 * r
            val y0 = if (top) inset else height - inset - 2 * r
            oval.set(x0, y0, x0 + 2 * r, y0 + 2 * r)
            val start = when (c) { CapsuleSize.Corner.TopLeft -> 190f; CapsuleSize.Corner.TopRight -> 280f; CapsuleSize.Corner.BottomRight -> 10f; CapsuleSize.Corner.BottomLeft -> 100f }
            canvas.drawArc(oval, start, 70f, false, paint)
        }
    }
}

/** 小工具：把一个视图的 LayoutParams 改成精确宽高（不同才改，避免多余 requestLayout）。 */
internal fun View.sizeTo(w: Int, h: Int) {
    val lp = layoutParams ?: ViewGroup.LayoutParams(w, h)
    if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; layoutParams = lp }
}
