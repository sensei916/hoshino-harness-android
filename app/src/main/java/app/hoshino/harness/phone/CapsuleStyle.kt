package app.hoshino.harness.phone

/**
 * m2.21：悬浮球迷你对话卡的配色与动效参数（View 系统，和 Compose 的 HoshinoTheme 同一套 token）。
 * 浅色 = Mika 参考图那张近白卡片（蓝色实心用户气泡、黑字回答、蓝色「新对话 / 回到」）；深色 = #1C1C1E 卡片。
 * 不做毛玻璃（用户 2026-11-30 明确不要）。纯数据，JVM 可测。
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
    /** m2.22 悬浮球底色：灰色半透明（深浅色同一种，压在任何壁纸上都克制）。 */
    val ball: Int = 0x8C767680.toInt(),
) {
    val cornerDp: Int get() = 24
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

        fun of(dark: Boolean, motion: String?): CapsuleStyle = CapsuleStyle(
            dark = dark,
            card = argb(if (dark) 0xFF161618L else 0xFFFFFFFFL),
            stroke = argb(if (dark) 0x14FFFFFFL else 0x00000000L),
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
