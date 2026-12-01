package app.hoshino.harness.phone

/**
 * m2.26 悬浮卡自由缩放（用户 2026-12-01 19:04「悬浮球全部界面都可自由缩放，不止虚拟屏」、19:05「任意一个角都能拖」）。
 *
 * 所有模式（对话 / 虚拟屏 / 接管；「更多」「请你决定」区只是在当前模式里自动长高）都是同一套：
 *  - 四个角都能拖，拖哪个角，对角固定，宽高同时变；双指捏合按中心等比缩放；
 *  - 宽高各自夹在 [Limits] 里（最小保证标题、控制行、输入行不截断；最大 = 屏幕减边距），卡片永远整个在屏幕里；
 *  - 尺寸按模式分别记住（prefs `phone_capsule`：`size_chat`、`size_screen_portrait`…，值 "宽x高" 像素）。
 * 纯函数，JVM 可测。
 */
object CapsuleSize {
    enum class Mode(val key: String, val label: String) { Chat("chat", "对话"), Screen("screen", "虚拟屏"), Takeover("takeover", "接管") }
    enum class Corner { TopLeft, TopRight, BottomLeft, BottomRight }

    data class Limits(val minW: Int, val minH: Int, val maxW: Int, val maxH: Int)

    /** 卡片最窄：标题行 + 「停止 / 接管 / ⋯」控制行放得下。 */
    const val MIN_W_DP = 264
    /** 卡片最矮（对话 / 画面区至少还剩一点）：标题 + 输入 + 回到 Hoshino + 一小块中间区。 */
    const val MIN_H_CHAT_DP = 240
    const val MIN_H_SCREEN_DP = 300
    /** 卡片离屏幕边至少留这么多。 */
    const val EDGE_DP = 8
    /** 中间区（对话 / 画面）最少高度：卡片被其他内容挤到不够时自动长高，不截断按钮。 */
    const val MIN_BODY_CHAT_DP = 88
    const val MIN_BODY_SCREEN_DP = 120

    fun prefKey(mode: Mode, landscape: Boolean): String = "size_" + mode.key + if (mode == Mode.Chat) "" else if (landscape) "_landscape" else "_portrait"

    fun encode(w: Int, h: Int): String = "${w}x$h"
    fun decode(v: String?): Pair<Int, Int>? {
        val parts = v?.split('x') ?: return null
        if (parts.size != 2) return null
        val w = parts[0].toIntOrNull() ?: return null; val h = parts[1].toIntOrNull() ?: return null
        return if (w > 0 && h > 0) w to h else null
    }

    fun limits(screenW: Int, screenH: Int, density: Float, mode: Mode): Limits {
        val edge = (EDGE_DP * density).toInt()
        val maxW = (screenW - 2 * edge).coerceAtLeast(1)
        val maxH = (screenH - 2 * edge).coerceAtLeast(1)
        val minH = ((if (mode == Mode.Chat) MIN_H_CHAT_DP else MIN_H_SCREEN_DP) * density).toInt()
        return Limits(minOf((MIN_W_DP * density).toInt(), maxW), minOf(minH, maxH), maxW, maxH)
    }

    /** 默认尺寸：对话 = 屏宽 −24dp（最多 380dp）× 屏高 60%（最多 520dp）；虚拟屏竖屏 288dp × 屏高 72%（最多 640dp），横屏更宽更矮。 */
    fun default(screenW: Int, screenH: Int, density: Float, mode: Mode, landscape: Boolean): Pair<Int, Int> {
        fun px(dp: Int) = (dp * density).toInt()
        val (w, h) = when {
            mode == Mode.Chat -> minOf(screenW - px(24), px(380)) to minOf((screenH * 0.60f).toInt(), px(520))
            landscape -> minOf(screenW - px(24), px(380)) to minOf((screenH * 0.52f).toInt(), px(420))
            else -> px(288) to minOf((screenH * 0.72f).toInt(), px(640))
        }
        return clampSize(w, h, limits(screenW, screenH, density, mode))
    }

    fun clampSize(w: Int, h: Int, l: Limits): Pair<Int, Int> = w.coerceIn(l.minW, l.maxW) to h.coerceIn(l.minH, l.maxH)

    /** 卡片整个留在屏幕里（距边 [edge]）。 */
    fun clampPosition(x: Float, y: Float, w: Float, h: Float, screenW: Int, screenH: Int, edge: Float): Pair<Float, Float> {
        val cx = if (w + 2 * edge >= screenW) (screenW - w) / 2f else x.coerceIn(edge, screenW - edge - w)
        val cy = if (h + 2 * edge >= screenH) (screenH - h) / 2f else y.coerceIn(edge, screenH - edge - h)
        return cx to cy
    }

    /**
     * 拖某个角：对角固定，宽高 = 起始 ± 手指位移，夹到 [l]，且拖动的那条边不出屏幕（[edge] 以内）。
     * [start] 是按下时卡片的外框（屏幕坐标）。
     */
    fun resizeByCorner(start: Box, corner: Corner, dx: Float, dy: Float, l: Limits, screenW: Int, screenH: Int, edge: Float): Box {
        val left = corner == Corner.TopLeft || corner == Corner.BottomLeft
        val top = corner == Corner.TopLeft || corner == Corner.TopRight
        val maxWByScreen = if (left) start.r - edge else screenW - edge - start.l
        val maxHByScreen = if (top) start.b - edge else screenH - edge - start.t
        val w = (if (left) start.w - dx else start.w + dx).coerceIn(l.minW.toFloat(), minOf(l.maxW.toFloat(), maxWByScreen).coerceAtLeast(l.minW.toFloat()))
        val h = (if (top) start.h - dy else start.h + dy).coerceIn(l.minH.toFloat(), minOf(l.maxH.toFloat(), maxHByScreen).coerceAtLeast(l.minH.toFloat()))
        val x = if (left) start.r - w else start.l
        val y = if (top) start.b - h else start.t
        return Box.of(x, y, w, h)
    }

    /** 双指捏合：以起始中心等比缩放，夹到 [l] 后整体挪回屏幕内。 */
    fun pinch(start: Box, scale: Float, l: Limits, screenW: Int, screenH: Int, edge: Float): Box {
        val s = scale.coerceIn(0.2f, 5f)
        val w = (start.w * s).coerceIn(l.minW.toFloat(), l.maxW.toFloat())
        val h = (start.h * s).coerceIn(l.minH.toFloat(), l.maxH.toFloat())
        val (x, y) = clampPosition(start.cx - w / 2f, start.cy - h / 2f, w, h, screenW, screenH, edge)
        return Box.of(x, y, w, h)
    }

    /**
     * 按下点落在哪个角的把手区里：角点向内 [inner]、向外 [outer] 的方块（外侧那圈在卡片外的透明边上）。
     * 不在任何角返回 null。[card] 为卡片外框（与触点同一坐标系）。
     */
    fun cornerAt(card: Box, x: Float, y: Float, inner: Float, outer: Float): Corner? {
        fun near(v: Float, edge: Float, inward: Int) = if (inward > 0) v >= edge - outer && v <= edge + inner else v <= edge + outer && v >= edge - inner
        val l = near(x, card.l, 1); val r = near(x, card.r, -1)
        val t = near(y, card.t, 1); val b = near(y, card.b, -1)
        return when {
            t && l -> Corner.TopLeft
            t && r -> Corner.TopRight
            b && l -> Corner.BottomLeft
            b && r -> Corner.BottomRight
            else -> null
        }
    }
}
