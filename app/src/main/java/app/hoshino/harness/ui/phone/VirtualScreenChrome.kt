package app.hoshino.harness.ui.phone

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.CapsuleStyle
import app.hoshino.harness.phone.OverlayMotion
import app.hoshino.harness.phone.PhoneTaskState
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.theme.HoshinoColors
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.chromeGlass

/** One independent shell for the app-owned controls. The view and all hit areas are separate. */
@Composable
internal fun VirtualChromeGroup(
    modifier: Modifier = Modifier,
    shape: Shape,
    verticalInset: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val motion = HoshinoTheme.motion
    val allowed = HoshinoTheme.allowsLiquid(LiquidSurface.VirtualControlChrome) && motion.enabled
    var pressed by remember { mutableStateOf(false) }
    val pulse by animateFloatAsState(
        if (allowed && pressed) 1f else 0f,
        HoshinoMotion.spring(motion, stiffness = 256f, damping = if (motion == MotionLevel.Subtle) .92f else .60f),
        label = "virtual control glass spring",
    )
    val observation = if (allowed) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            try {
                pressed = true
                do { val event = awaitPointerEvent(PointerEventPass.Initial) } while (event.changes.any { it.pressed })
            } finally { pressed = false }
        }
    } else Modifier
    Box(modifier.then(observation)) {
        if (allowed) Spacer(Modifier.matchParentSize().padding(vertical = verticalInset)
            .graphicsLayer {
                val p = pulse.coerceIn(0f, 1.15f)
                scaleX = 1f + .010f * p
                scaleY = 1f + .022f * p
            }.chromeGlass(LiquidSurface.VirtualControlChrome, shape, strength = .73f))
        content()
    }
}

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

    /** The layer scales around the source anchor; Compose retains the current velocity on interruption. */
    fun enter(level: MotionLevel): EnterTransition =
        if (!level.enabled) EnterTransition.None
        else scaleIn(HoshinoMotion.pageSpring(level), initialScale = OverlayMotion.FROM_SCALE, transformOrigin = origin) +
            fadeIn(HoshinoMotion.spring(level, stiffness = HoshinoMotion.CONTROL_STIFFNESS, damping = 1f))

    /** An interrupted return follows the same spring and anchor. */
    fun exit(level: MotionLevel): ExitTransition =
        if (!level.enabled) ExitTransition.None
        else scaleOut(HoshinoMotion.pageSpring(level), targetScale = OverlayMotion.FROM_SCALE, transformOrigin = origin) +
            fadeOut(HoshinoMotion.spring(level, stiffness = HoshinoMotion.CONTROL_STIFFNESS, damping = 1f))

    /** 底下的对话页：不滑走，只轻轻压暗，让「放大」成为唯一的运动。 */
    fun under(level: MotionLevel): ExitTransition =
        if (!level.enabled) ExitTransition.None else fadeOut(HoshinoMotion.pageSpring(level), targetAlpha = 0.9f)

    fun underReturn(level: MotionLevel): EnterTransition =
        if (!level.enabled) EnterTransition.None else fadeIn(HoshinoMotion.pageSpring(level), initialAlpha = 0.9f)

    /** 状态色：干活 = 强调蓝，要你 / 你在操作 / 等解锁 = 橙，空闲 = 三级灰。 */
    fun statusColor(c: HoshinoColors, s: PhoneTaskState.Status, manual: Boolean): Color = when {
        manual || s == PhoneTaskState.Status.NeedsUser || s == PhoneTaskState.Status.Approval || s == PhoneTaskState.Status.WaitingForUser || s == PhoneTaskState.Status.TakenOver || s == PhoneTaskState.Status.WaitingUnlock -> c.warning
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

