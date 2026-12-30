// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.os.Build
import android.view.WindowManager
import kotlinx.coroutines.cancel
import app.hoshino.harness.phone.CapsuleMetrics.IME_TOP

internal fun PhoneCapsule.Host.imeTarget(keyboard: Int): Float {
    val screen = ctx.resources.displayMetrics.heightPixels
    val bottom = cardY + if (card.height > 0) card.height else cardH
    val available = if (keyboard > 0) (screen - keyboard).toFloat() else screen * IME_TOP
    return (bottom - available).coerceIn(0f, (cardY - edge).coerceAtLeast(0f))
}

internal fun PhoneCapsule.Host.focusable(on: Boolean) {
    if (!cardAdded) {
        typing = false
        liftAnim?.cancel()
        liftTarget = 0f
        liftVelocity = 0f
        if (imeLift != 0f) { imeLift = 0f; layoutCard() }
        return
    }
    typing = on
    cardParams.flags = if (on) cardParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else cardParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    cardParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    runCatching { wm.updateViewLayout(cardFrame, cardParams) }
    val keyboard = if (on && android.os.Build.VERSION.SDK_INT >= 30)
        cardFrame.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 else 0
    slideForIme(if (on) imeTarget(keyboard) else 0f)
    if (on) cardFrame.requestApplyInsets()
}

internal fun PhoneCapsule.Host.slideForIme(target: Float) {
    if (target == liftTarget && liftAnim?.isRunning == true || target == imeLift && liftAnim?.isRunning != true) return
    liftTarget = target
    val velocity = if (liftAnim?.isRunning == true) liftVelocity else 0f
    liftAnim?.cancel()
    val response = CapsuleMorph.response(st.motion)
    if (response <= 0f) {
        imeLift = target
        if (gestureOn || alwaysFull) layoutCard() else fitWindow()
        return
    }
    val spring = CapsuleMorph.Spring(imeLift, target, velocity, response, damping = 0.95f)
    val seconds = spring.settleSeconds(eps = 0.5f).coerceAtLeast(0.016f)
    stageFullOn()
    liftAnim = android.animation.ValueAnimator.ofFloat(0f, seconds).apply {
        duration = (seconds * 1000).toLong(); interpolator = linear
        addUpdateListener {
            val time = it.animatedValue as Float
            imeLift = spring.value(time).coerceAtLeast(0f)
            liftVelocity = spring.velocity(time)
            layoutCard()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (cancelled) return
                imeLift = target
                liftVelocity = 0f
                stageSettle()
            }
        })
        start()
    }
}
