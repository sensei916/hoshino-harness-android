package app.hoshino.harness.phone

/**
 * m2.21：悬浮球迷你对话卡的配色与动效参数（View 系统，和 Compose 的 HoshinoTheme 同一套 token）。
 * 浅色 = Mika 参考图那张近白卡片（蓝色实心用户气泡、黑字回答、蓝色「新对话 / 回到」）；深色 = #161618 卡片。
 * 不做毛玻璃（用户 2026-11-30 明确不要）。纯数据，JVM 可测。
 *
 * m2.25：补齐卡片的细描边 / 阴影、危险色、按钮与间距尺寸（4/8 栅格、触控 ≥ 44dp），所有悬浮窗控件只从这里取值。
 */
data class CapsuleStyle(
    val dark: Boolean,
    val card: Int,
    val stroke: Int,
    val ink: Int,
    val ink2: Int,
    val ink3: Int,
    val accent: Int,
    val onAccent: Int,
    val answer: Int,
    val fill: Int,
    /** 动效时长倍率（0 = 关闭）。 */
    val motion: Float,
    /** m2.25 悬浮球底色：中性灰 72%（iOS systemGray 系），浅色页面上是中灰、深色页面上是深灰，白字都清楚；外加一圈极淡白边（深色背景上靠它）。 */
    val ball: Int = 0xB8636369.toInt(),
    /** 「需要你」「你在操作」的提示色（系统橙）。 */
    val warn: Int = if (dark) 0xFFFF9F0A.toInt() else 0xFFF08A00.toInt(),
    /** 停止等危险操作的文字色。 */
    val danger: Int = if (dark) 0xFFFF453A.toInt() else 0xFFE0302A.toInt(),
    /** 卡片阴影色（深色不用阴影，只靠描边）。 */
    val shadow: Int = if (dark) 0 else 0x2E000000,
    /**
     * m2.27 主操作色（用户 2026-12-01 20:51「白色为主，蓝色只作点缀」）：主按钮改墨色实心（浅色 #1D1D1F / 深色 #F5F5F7），
     * 蓝色 [accent] 只留给图标、链接、选中态、发送键与进度点。
     */
    val primary: Int = if (dark) 0xFFF5F5F7.toInt() else 0xFF1D1D1F.toInt(),
    val onPrimary: Int = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
    /** m2.27 用户气泡：浅灰底 + 正文色（原来是整块蓝），AI 回答无底。 */
    val userBubble: Int = if (dark) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt(),
) {
    val cornerDp: Int get() = CARD_CORNER_DP
    val bubbleDp: Int get() = 18
    val tailDp: Int get() = 6

    /** 气泡四角（左上、右上、右下、左下；GradientDrawable.cornerRadii 每角两个值）：用户右下尾角，AI 左下尾角。 */
    fun bubbleRadii(user: Boolean, density: Float): FloatArray {
        val r = bubbleDp * density; val t = tailDp * density
        val corners = if (user) floatArrayOf(r, r, t, r) else floatArrayOf(r, r, r, t)
        return FloatArray(8) { corners[it / 2] }
    }

    companion object {
        private fun argb(v: Long) = v.toInt()

        /** 圆角体系：卡片 24、虚拟屏画面 16（悬浮卡、对话小窗、虚拟屏页同一个值）、按钮全圆。 */
        const val CARD_CORNER_DP = 24
        const val CARD_PAD_DP = 12
        const val SCREEN_CORNER_DP = 16
        /** 触控区下限（Apple HIG 44pt / Material 48dp 取 44）。 */
        const val TOUCH_DP = 44
        /** 按钮可见高度 = 触控高度（胶囊按钮本身就是 44）。 */
        const val BUTTON_DP = 44
        const val ICON_DP = 20
        const val GAP_DP = 8

        fun of(dark: Boolean, motion: String?): CapsuleStyle = CapsuleStyle(
            dark = dark,
            card = argb(if (dark) 0xFF161618L else 0xFFFFFFFFL),
            // 浅色也要一圈极淡的描边：白卡压在白色 App 上时边界靠它，不靠阴影（阴影只是加分）。
            stroke = argb(if (dark) 0x1AFFFFFFL else 0x14000000L),
            ink = argb(if (dark) 0xFFF5F5F7L else 0xFF1D1D1FL),
            ink2 = argb(if (dark) 0xFFA1A1A6L else 0xFF6E6E73L),
            ink3 = argb(if (dark) 0xFF6E6E73L else 0xFF9E9EA4L),
            accent = argb(if (dark) 0xFF0A84FFL else 0xFF0071E3L),
            onAccent = argb(0xFFFFFFFFL),
            answer = argb(0x00000000L),
            fill = argb(if (dark) 0xFF2C2C2EL else 0xFFF2F2F7L),
            motion = when (motion?.lowercase()) { "off" -> 0f; "subtle" -> 0.7f; "rich" -> 1.15f; else -> 1f },
        )
    }
}

/**
 * m2.25 悬浮层（悬浮球 / 迷你卡）统一的一套动效参数，参考 Mika OverlayMotion：
 *  - 窗口一下就是最终的大小和位置，里面的内容只靠图层（scale / alpha）从「球所在的那一侧」长出来，绝不逐帧改窗口；
 *  - 缩放原点始终夹在卡片自身范围内（x 取贴边那一侧，y 取球心在卡片上的比例并夹到 0..1），所以缩放中的内容永远在窗口里，
 *    不会被窗口矩形切出直角（m2.23 以球心为原点、0.3 起缩，原点常在卡片窗口外 → 卡片被窗口边切成方角，「R 角闪」的主因之一）；
 *  - 一条减速曲线 + 一对时长：展开 240ms 减速、收起 180ms 加速；透明度两倍速（一出来就清楚、收起最后才淡完）。
 *  - 动效强度只缩放时长（0 = 直接到位）；系统「移除动画」按 0 处理。
 */
object OverlayMotion {
    const val IN_MS = 240L
    const val OUT_MS = 180L
    const val FROM_SCALE = 0.6f
    /** 悬浮球淡出 / 淡入（收进卡片、吸边换位）。 */
    const val FADE_MS = 160L
    /** 拖动松手后滑到边上。 */
    const val SNAP_MS = 220L
    /** 闲置后悬浮球的不透明度（吸边半隐藏时同样）。 */
    const val IDLE_ALPHA = 0.6f

    /** 减速 (0,0,0.2,1)，与应用内 HoshinoMotion.Decelerate / Mika MikaMotion.Decelerate 同一条。 */
    val DECELERATE = floatArrayOf(0f, 0f, 0.2f, 1f)
    /** 加速 (0.4,0,1,1)：收起、淡出。 */
    val ACCELERATE = floatArrayOf(0.4f, 0f, 1f, 1f)

    fun duration(base: Long, motion: Float): Long = if (motion <= 0f) 0L else (base * motion).toLong()

    /** 展开进度 v（0..1）→ 缩放。 */
    fun scaleAt(v: Float): Float = FROM_SCALE + (1f - FROM_SCALE) * v.coerceIn(0f, 1f)

    /** 展开进度 v → 透明度（两倍速）。 */
    fun alphaAt(v: Float): Float = (v.coerceIn(0f, 1f) * 2f).coerceAtMost(1f)

    /**
     * 缩放原点（卡片自身坐标，像素）：x 贴球所在的一侧，y 为球心相对卡片上边的位置，夹在卡片内。
     * [ballCenterY]、[cardTop] 是屏幕坐标；[cardW]/[cardH] 是卡片（不含阴影边）的尺寸。
     */
    fun origin(ballOnLeft: Boolean, ballCenterY: Int, cardTop: Int, cardW: Int, cardH: Int): Pair<Float, Float> {
        val x = if (ballOnLeft) 0f else cardW.toFloat()
        val y = (ballCenterY - cardTop).toFloat().coerceIn(0f, cardH.toFloat().coerceAtLeast(0f))
        return x to y
    }
}

/**
 * m2.25 悬浮球的几何（纯函数，像素）。窗口 = 可见圆 + 四周 [room]（给抗锯齿边和阴影留地方，圆永远不碰窗口边，
 * 不会被窗口矩形切出平边 / 方角）；贴边时可见圆离屏幕边 [margin]；吸边半隐藏时圆心正好在屏幕边上，只露半个圆。
 * 状态切换（贴边 ⇄ 半隐藏）窗口尺寸不变，只换位置。
 */
object BallGeometry {
    fun windowSize(diameter: Int, room: Int): Int = diameter + 2 * room

    /** 窗口左边 x。 */
    fun windowX(left: Boolean, screenW: Int, diameter: Int, room: Int, margin: Int, tucked: Boolean): Int =
        if (left) { if (tucked) -room - diameter / 2 else margin - room }
        else { if (tucked) screenW - room - diameter / 2 else screenW - margin - diameter - room }

    /** 可见圆心的屏幕 x（判断贴哪边、卡片从哪侧长出来）。 */
    fun centerX(windowX: Int, diameter: Int, room: Int): Int = windowX + room + diameter / 2
}
