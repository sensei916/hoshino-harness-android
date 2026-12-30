// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.Color

internal object CapsuleMetrics {
    val GREEN = Color.parseColor("#FF34C759")
    const val FADE_AFTER_MS = 3_000L
    const val DEFAULT_PREVIEW_DP = 180
    /** m2.25 悬浮球：44dp 圆（触控 ≥ 44），窗口四周再留 6dp 给抗锯齿边和投影，贴边时离屏幕边 4dp。 */
    const val BALL_DP = 44
    const val BALL_ROOM_DP = 6
    const val BALL_MARGIN_DP = 4
    /** 卡片窗口四周留给阴影的边。 */
    const val CARD_ROOM_DP = 14
    const val DEFAULT_LANDSCAPE_DP = 320
    /** Smallest picture: about the size of the ball plus a little, so it can be shrunk almost away. */
    const val MIN_PREVIEW_DP = 64
    const val HEADER_DP = 44
    /** Corner handle touch area (44 dp). */
    const val HANDLE_DP = 44
    /** Fallback height of the controls before they were measured. */
    const val CONTROLS_DP = 120
    const val SCREEN_MARGIN_DP = 8
    /** 有虚拟屏时卡片最窄（标题、控制行、输入行放得下）。 */
    const val MIN_CARD_DP = 288
    const val CHAT_CARD_MAX_DP = 380
    const val CHAT_MIN_DP = 160
    const val CHAT_MAX_DP = 360
    const val PASTE_SETTLE_MS = 300L
    /** 附件 chip 高度。 */
    const val CHIP_DP = 40
    /** 标题栏往下一甩（≥ 这个速度，dp/s）= 收起。 */
    const val FLING_DOWN_DP = 1400
    /** 打字时卡片底边不低于屏幕这个比例（输入法大约占下面 40%）。 */
    const val IME_TOP = 0.52f
}
