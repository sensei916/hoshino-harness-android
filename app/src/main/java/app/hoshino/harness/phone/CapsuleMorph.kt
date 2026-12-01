package app.hoshino.harness.phone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/** 一个矩形（浮点像素，舞台坐标）。纯数据，JVM 可测（不用 android.graphics.RectF）。 */
data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    fun offset(dx: Float, dy: Float) = Box(l + dx, t + dy, r + dx, b + dy)
    fun inset(d: Float) = Box(l + d, t + d, r - d, b - d)
    fun contains(x: Float, y: Float) = x >= l && x <= r && y >= t && y <= b

    companion object {
        fun of(x: Float, y: Float, w: Float, h: Float) = Box(x, y, x + w, y + h)
        fun circle(cx: Float, cy: Float, radius: Float) = Box(cx - radius, cy - radius, cx + radius, cy + radius)
    }
}

/**
 * m2.26 悬浮球 ⇄ 卡片的「灵动岛式」形变（用户 2026-12-01 19:05 / 19:06）。
 *
 * 以球为奇点，同一个形状连续形变：圆 → 圆角矩形，位置、宽高、圆角半径、底色由同一个进度 p 插值（0 = 球，1 = 卡片）。
 *  - 吐出（展开）：p 由欠阻尼弹簧驱动（响应 0.45s、阻尼比 0.78，接近 SwiftUI `.spring(response: 0.45, dampingFraction: 0.78)`），
 *    带初速度 [EXPAND_V0]，从球心爆发式长出，约 2% 微过冲后稳住；
 *  - 吸入（收起）：p 走三次方加速曲线 `p = from·(1 − f³)`，前段几乎不动（内容先淡出），末段加速，最后一下被球吞没；
 *  - 内容透明度只是 p 的函数（展开时形状够大才淡入、收起时先淡出），不另起动画；内容不缩放，只被形状裁剪。
 * 不叠任何别的效果（无模糊、无渐变、无二次缩放）。动效强度只缩放时间（0 = 直接到位，系统「移除动画」按 0）。
 */
object CapsuleMorph {
    /** 弹簧响应（秒，一个无阻尼周期）：灵动岛约 0.4–0.5s。 */
    const val RESPONSE_S = 0.45f
    /** 阻尼比：0.78 → 约 2% 过冲。 */
    const val DAMPING = 0.78f
    /** 展开初速度（进度/秒）：从球里「吐出来」的爆发感；不加时起步太温。 */
    const val EXPAND_V0 = 4f
    /** 弹簧落定阈值（进度）。 */
    const val SETTLE_EPS = 0.002f
    /** 吸入基准时长。 */
    const val SWALLOW_MS = 280L
    /** 展开时内容在 p ∈ [IN_FROM, IN_TO] 淡入（形状够大以后）。 */
    const val IN_FROM = 0.5f
    const val IN_TO = 0.85f
    /** 收起时内容在 p ∈ [OUT_TO, 1] 先淡完，之后才是形状被吸进去。 */
    const val OUT_TO = 0.78f
    /** 底色在 p ∈ [0, COLOR_TO] 从球色过渡到卡片色。 */
    const val COLOR_TO = 0.45f
    /** 球上的字（H / 步数）在 p ∈ [0, LABEL_TO] 淡掉。 */
    const val LABEL_TO = 0.18f

    /**
     * 解析解阻尼弹簧（质量 1）：ω = 2π / response，ζ = damping，x(t) = to + e^{−ζωt}(A cos ω_d t + B sin ω_d t)。
     * 中途反向时从当前位置、当前速度接着走，速度连续。
     */
    class Spring(val from: Float, val to: Float, val v0: Float = 0f, response: Float = RESPONSE_S, damping: Float = DAMPING) {
        private val z = damping.toDouble().coerceIn(0.05, 0.999)
        private val w = 2.0 * PI / response.toDouble().coerceAtLeast(0.01)
        private val wd = w * sqrt(1 - z * z)
        private val a = (from - to).toDouble()
        private val bb = (v0 + z * w * a) / wd

        fun value(tSec: Float): Float {
            val t = tSec.toDouble()
            return (to + exp(-z * w * t) * (a * cos(wd * t) + bb * sin(wd * t))).toFloat()
        }

        fun velocity(tSec: Float): Float {
            val t = tSec.toDouble(); val e = exp(-z * w * t); val c = cos(wd * t); val s = sin(wd * t)
            return (e * (-z * w * (a * c + bb * s) + (-a * wd * s + bb * wd * c))).toFloat()
        }

        /** 包络 e^{−ζωt}·√(A²+B²) 小于 [eps] 的时刻（秒）：之后误差肉眼不可见，直接落到 [to]。 */
        fun settleSeconds(eps: Float = SETTLE_EPS): Float {
            val amp = hypot(a, bb)
            if (amp <= eps) return 0f
            return (ln(amp / eps) / (z * w)).toFloat()
        }
    }

    /** 吸入曲线：f ∈ [0,1] 的时间进度 → p。三次方加速：末段最快（被吞没）。 */
    fun swallow(from: Float, f: Float): Float { val x = f.coerceIn(0f, 1f); return from * (1f - x * x * x) }

    /** 吸入时长（毫秒）：从半开处收起按比例短一些，但不少于 40%。 */
    fun swallowMs(from: Float, motion: Float): Long = if (motion <= 0f) 0L else (SWALLOW_MS * motion * from.coerceIn(0.4f, 1f)).toLong()

    /** 弹簧整体时长随动效强度：响应按倍率缩放（0 = 直接到位）。 */
    fun response(motion: Float): Float = RESPONSE_S * motion

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** 形状外框：球 → 卡片，p 不夹（允许弹簧过冲时比卡片略大）。 */
    fun shape(ball: Box, card: Box, p: Float): Box = Box(lerp(ball.l, card.l, p), lerp(ball.t, card.t, p), lerp(ball.r, card.r, p), lerp(ball.b, card.b, p))

    /**
     * 圆角：前段保持「短边一半」（圆 → 胶囊，像水滴从球里鼓出来），到 p = [ROUND_TO] 平滑过渡到卡片圆角；
     * 永远不超过短边一半。p = 0 时正好是球的半径（形状 = 球）。
     */
    fun radius(cardRadius: Float, p: Float, shape: Box): Float {
        val half = (minOf(shape.w, shape.h) / 2f).coerceAtLeast(0f)
        val t = smooth(p / ROUND_TO)
        return lerp(half, cardRadius, t).coerceIn(0f, half)
    }

    /** 圆角在 p ∈ [0, ROUND_TO] 从「全圆」过渡到卡片圆角。 */
    const val ROUND_TO = 0.7f

    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    /** 内容透明度：展开时形状长到够大才淡入；收起时一开始就先淡出。 */
    fun contentAlpha(p: Float, opening: Boolean): Float =
        if (opening) smooth((p - IN_FROM) / (IN_TO - IN_FROM)) else smooth((p - OUT_TO) / (1f - OUT_TO))

    /** 球上字的透明度。 */
    fun labelAlpha(p: Float): Float = 1f - smooth(p / LABEL_TO)

    /** 底色：球色 → 卡片色（ARGB 各通道线性插值）。 */
    fun fill(ballColor: Int, cardColor: Int, p: Float): Int {
        val t = (p / COLOR_TO).coerceIn(0f, 1f)
        fun ch(c: Int, s: Int) = (c ushr s) and 0xFF
        fun mix(s: Int) = (ch(ballColor, s) + (ch(cardColor, s) - ch(ballColor, s)) * t + 0.5f).toInt().coerceIn(0, 255) shl s
        return mix(24) or mix(16) or mix(8) or mix(0)
    }

    /** 测试 / 文档用：弹簧从 0 到 1（带初速度）的峰值与落定时间。 */
    fun expandPeak(response: Float = RESPONSE_S, damping: Float = DAMPING, v0: Float = EXPAND_V0): Pair<Float, Float> {
        val s = Spring(0f, 1f, v0, response, damping)
        var peak = 0f; var t = 0f
        while (t < 1.5f) { peak = maxOf(peak, s.value(t)); t += 0.001f }
        return peak to s.settleSeconds()
    }

    fun nearlyEqual(a: Float, b: Float, eps: Float = 1e-3f) = abs(a - b) <= eps
}
