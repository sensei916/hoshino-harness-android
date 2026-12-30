// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.cancel

internal fun PhoneCapsule.Host.updateDecision(text: String, choices: List<Pair<String, () -> Unit>>) {
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(12), px(10), px(12), px(12))
        background = glass.background(st.fill, px(16).toFloat())
        addView(TextView(ctx).apply { this.text = text; setTextColor(st.ink); textSize = 14f; setLineSpacing(px(2).toFloat(), 1f) })
        // 两个以内一行；三个以上分两行，按钮不被挤成半个字。
        choices.chunked(2).forEachIndexed { r, chunk ->
            val pills = chunk.mapIndexed { i, (label, act) ->
                ui.pill(label, if (r == 0 && i == 0) CapsuleWidgets.Kind.Primary else CapsuleWidgets.Kind.Secondary) { act() }.apply {
                    // 次操作在浅底区块里用卡片色做底，和区块拉开一层。
                    if (r != 0 || i != 0) background = glass.background(st.card, px(CapsuleStyle.BUTTON_DP).toFloat())
                }
            }
            addView(ui.row(CapsuleStyle.GAP_DP, *pills.toTypedArray()), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(if (r == 0) 10 else 8) })
        }
    }
    actions.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
}

/** m2.12: what the ball says — ✓ / ! / 🔒 / steps of this task / H ([BallFace]). */
internal fun PhoneCapsule.Host.updateFace(needsYou: Boolean) {
    val s = controller.state.value
    val text = BallFace.label(doneShown, needsYou, s.status, BallFace.stepsOfTask(s.stepCount, stepBase))
    dot.setLabel(text, BallFace.textSp(text))
    dot.contentDescription = when (text) { "✓" -> "Hoshino 悬浮球：任务完成"; "!" -> "Hoshino 悬浮球：需要你处理"; "H" -> "Hoshino 悬浮球"; "🔒" -> "Hoshino 悬浮球：等待解锁"; else -> "Hoshino 悬浮球：已做 $text 步" }
}

/**
 * m2.12 吸边半隐藏 / m2.25 换位方式：先淡出（160ms）→ 窗口一步挪到新位置 → 再淡入，窗口尺寸不变、不逐帧 updateViewLayout。
 * m2.23 是 220ms 内每帧改窗口 x，窗口与内容不同步（一帧旧位置一帧新位置），贴边时边角一抖一抖。
 */
internal fun PhoneCapsule.Host.setTucked(on: Boolean, animate: Boolean = true) {
    if (on == tucked) return
    tucked = on
    val target = ballX(on)
    tuckAnim?.cancel(); tuckAnim = null
    val endFace = if (on) OverlayMotion.IDLE_ALPHA else 1f
    if (!dotAdded || !animate || st.motion <= 0f || ballHidden) {
        dotParams.x = target; if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
        if (!ballHidden) { faceAnim?.cancel(); dot.face = endFace }
        return
    }
    animateFace(0f, OverlayMotion.FADE_MS, accel) {
        if (tucked != on) return@animateFace
        dotParams.x = target; runCatching { wm.updateViewLayout(dot, dotParams) }
        // 换完位置等一帧再淡入：新位置那一帧还是透明的，不会看到「旧位置的球跳到新位置」。
        dot.postOnAnimation { if (tucked == on && !ballHidden) animateFace(endFace, OverlayMotion.FADE_MS, decel) }
    }
}

/** 球的不透明度只画在画笔上（[BallView.face]），一个 ValueAnimator 统一管。 */
internal fun PhoneCapsule.Host.animateFace(to: Float, baseMs: Long, interp: android.animation.TimeInterpolator, end: (() -> Unit)? = null) {
    faceAnim?.cancel(); faceAnim = null
    val ms = OverlayMotion.duration(baseMs, st.motion)
    if (ms <= 0L || dot.face == to) { dot.face = to; end?.invoke(); return }
    faceAnim = android.animation.ValueAnimator.ofFloat(dot.face, to).apply {
        duration = ms; interpolator = interp
        addUpdateListener { dot.face = it.animatedValue as Float }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) end?.invoke() }
        })
        start()
    }
}

internal fun PhoneCapsule.Host.showFace(to: Float) { if (!ballHidden) animateFace(to, OverlayMotion.FADE_MS, decel) }

/**
 * 卡片展开：球不再接收触摸（透明的窗口不能挡住下面的 App）。m2.26：球不淡出——形变的第一帧就是一个和它重合的圆，
 * 那一帧画完才把球藏起（[expand]）；吸边半隐藏的球先原地藏起再回到贴边位置。
 */
internal fun PhoneCapsule.Host.hideBall() {
    ballHidden = true
    fadeJob?.cancel()
    faceAnim?.cancel(); faceAnim = null
    if (st.motion <= 0f) dot.face = 0f
    if (tucked) { tucked = false; dot.face = 0f; dotParams.x = ballX(false) }
    dotParams.flags = dotParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
}

/** 卡片收起动画播完：球在原处淡回来，恢复触摸。 */
internal fun PhoneCapsule.Host.showBall(instant: Boolean = false) {
    if (!ballHidden) return
    ballHidden = false
    dotParams.flags = dotParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
    if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
    // 吸入的最后一帧形状就是球：球直接以原样出现，不再淡入（不会出现两次）。
    if (instant) { faceAnim?.cancel(); faceAnim = null; dot.face = 1f } else animateFace(1f, OverlayMotion.FADE_MS, decel)
    scheduleFade()
}

/** 用时（m2.27：预览帧率诊断行已删）。 */
internal fun PhoneCapsule.Host.tick() {
    val state = currentSid()?.let { Hoshino.store.state(it).value }
    val turn = state?.turnMarks?.lastOrNull()
    val start = state?.pendingTurn?.elapsedStart ?: turn?.elapsedStart
    val text = if (state?.running == true && start != null) {
        app.hoshino.harness.core.formatLiveElapsed(
            app.hoshino.harness.core.elapsedSince(start, android.os.SystemClock.elapsedRealtime()),
        )
    } else {
        (model.elapsedMs(android.os.SystemClock.elapsedRealtime()) ?: turn?.elapsedMs)
            ?.let { app.hoshino.harness.core.formatLiveElapsed(it) }.orEmpty()
    }
    if (elapsed.text != text) elapsed.text = text
}
