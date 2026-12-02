package app.hoshino.harness.ui.phone

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.CapsuleStyle
import app.hoshino.harness.phone.OverlayMotion
import app.hoshino.harness.phone.PhoneTaskState
import app.hoshino.harness.ui.theme.HoshinoColors
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.MotionLevel

/**
 * m2.25 虚拟屏三处界面（悬浮卡、对话小窗、虚拟屏页）共用的外观与过渡：同一个画面圆角、同一种接管描边、同一个缩放把手、
 * 同一组状态色，以及小窗 ⇄ 全屏的「从小窗处放大」过渡。
 */
object VirtualScreenChrome {
    /** 画面圆角（与悬浮卡一致）。 */
    val corner: Dp = CapsuleStyle.SCREEN_CORNER_DP.dp

    /**
     * 打开虚拟屏页时从哪里长出来（屏幕比例坐标）。小窗 / 状态条在导航前写入自己的中心，页面就从那里放大；
     * 返回时缩回同一点。默认屏幕上方居中（状态条的位置）。
     */
    @Volatile var origin: TransformOrigin = TransformOrigin(0.5f, 0.12f)

    /** 页面进入：从 [origin] 0.6→1 放大 + 淡入（透明度两倍速），240ms 减速——与悬浮卡展开同一组参数（[OverlayMotion]）。 */
    fun enter(level: MotionLevel): EnterTransition =
        if (!level.enabled) EnterTransition.None
        else scaleIn(tween(HoshinoMotion.ms(level, OverlayMotion.IN_MS.toInt()), easing = HoshinoMotion.Decelerate), initialScale = OverlayMotion.FROM_SCALE, transformOrigin = origin) +
            fadeIn(tween(HoshinoMotion.ms(level, OverlayMotion.IN_MS.toInt() / 2), easing = HoshinoMotion.Decelerate))

    /** 返回：缩回 [origin]，180ms 加速（淡出在后半段才走完）。 */
    fun exit(level: MotionLevel): ExitTransition =
        if (!level.enabled) ExitTransition.None
        else scaleOut(tween(HoshinoMotion.ms(level, OverlayMotion.OUT_MS.toInt()), easing = Accelerate), targetScale = OverlayMotion.FROM_SCALE, transformOrigin = origin) +
            fadeOut(tween(HoshinoMotion.ms(level, OverlayMotion.OUT_MS.toInt()), easing = Accelerate))

    /** 底下的对话页：不滑走，只轻轻压暗，让「放大」成为唯一的运动。 */
    fun under(level: MotionLevel): ExitTransition =
        if (!level.enabled) ExitTransition.None else fadeOut(tween(HoshinoMotion.ms(level, OverlayMotion.IN_MS.toInt())), targetAlpha = 0.9f)

    fun underReturn(level: MotionLevel): EnterTransition =
        if (!level.enabled) EnterTransition.None else fadeIn(tween(HoshinoMotion.ms(level, OverlayMotion.OUT_MS.toInt())), initialAlpha = 0.9f)

    private val Accelerate = androidx.compose.animation.core.CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** 状态色：干活 = 强调蓝，要你 / 你在操作 / 等解锁 = 橙，空闲 = 三级灰。 */
    fun statusColor(c: HoshinoColors, s: PhoneTaskState.Status, manual: Boolean): Color = when {
        manual || s == PhoneTaskState.Status.NeedsUser || s == PhoneTaskState.Status.Approval || s == PhoneTaskState.Status.TakenOver || s == PhoneTaskState.Status.WaitingUnlock -> c.warning
        s == PhoneTaskState.Status.Working -> c.accent
        else -> c.text3
    }

    val warn: Color = Color(0xFFFF9F0A)
}

/** 接管时画面外的一圈橙色描边：与画面同一圆角、内缩半个线宽的连续圆弧（不会被圆角裁成断角）。 */
fun Modifier.takeoverRing(on: Boolean, color: Color = VirtualScreenChrome.warn, corner: Dp = VirtualScreenChrome.corner): Modifier =
    if (!on) this else drawWithContent {
        drawContent()
        val w = 2.5.dp.toPx(); val h = w / 2
        val r = corner.toPx() - h
        drawRoundRect(color, topLeft = Offset(h, h), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(r, r), style = Stroke(w))
    }

/** 右下角缩放把手：与画面圆角同心的一段短弧（44dp 触控区由调用方给）。 */
@Composable
fun ScreenGrip(modifier: Modifier = Modifier, corner: Dp = VirtualScreenChrome.corner) {
    Canvas(modifier.size(44.dp)) {
        val inset = 5.dp.toPx()
        val r = (corner.toPx() - inset).coerceAtLeast(6.dp.toPx())
        val right = size.width - inset; val bottom = size.height - inset
        val stroke = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round)
        drawArc(Color.Black.copy(alpha = 0.25f), 10f, 70f, false, topLeft = Offset(right - 2 * r, bottom - 2 * r + 0.5.dp.toPx()), size = Size(2 * r, 2 * r), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
        drawArc(Color.White.copy(alpha = 0.85f), 10f, 70f, false, topLeft = Offset(right - 2 * r, bottom - 2 * r), size = Size(2 * r, 2 * r), style = stroke)
    }
}

/** 把一个元素在根坐标里的中心写成 [VirtualScreenChrome.origin]（导航到虚拟屏页之前调用）。 */
fun rememberOriginOf(bounds: Rect?, rootW: Float, rootH: Float) {
    if (bounds == null || rootW <= 0f || rootH <= 0f) return
    VirtualScreenChrome.origin = TransformOrigin((bounds.center.x / rootW).coerceIn(0f, 1f), (bounds.center.y / rootH).coerceIn(0f, 1f))
}

