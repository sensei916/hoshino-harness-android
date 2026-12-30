// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.PixelFormat
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.hoshino.harness.phone.CapsuleMetrics.FADE_AFTER_MS

/**
 * 醒来 → 闲置 [FADE_AFTER_MS] 后只做一件事：能吸边就吸边（淡出 → 换位 → 以 60% 淡入），不能就原地淡到 60%。
 * m2.23 是先淡到 40%、再逐帧滑半个身位，两段各自的动画叠在一起。
 */
internal fun PhoneCapsule.Host.scheduleFade() {
    fadeJob?.cancel()
    if (ballHidden) return
    setTucked(false)
    if (!tucked && dot.face < 1f && faceAnim?.isRunning != true) showFace(1f)
    fadeJob = scope.launch {
        delay(FADE_AFTER_MS)
        if (!cardAdded && !touching && !ballHidden) {
            if (BallFace.shouldTuck(tuckSetting.on.value, lastNeedsYou, cardAdded, touching, doneShown)) setTucked(true)
            else animateFace(OverlayMotion.IDLE_ALPHA, 300L, decel)
        }
    }
}

/**
 * Ball: drag moves it (snaps to the edge, never a click); single tap opens the panel with its control panel; double
 * tap minimizes (an open panel goes back to the ball and stops rendering). The single tap waits for the double-tap
 * timeout ([ViewConfiguration.getDoubleTapTimeout]) so the two never both fire.
 */
internal fun PhoneCapsule.Host.installDrag() {
    val taps = TapClassifier(touchSlop.toFloat(), doubleTapTimeout)
    var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
    var pending: Job? = null
    var longPress: Job? = null
    var talking = false
    dot.setOnTouchListener { _, e ->
        val now = e.eventTime
        // m2.10：长按（没挪动）开始说话；说话时手指移动只用来选落点，不拖球，抬起即松开
        if (talking) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> capsuleVoice.move(e.rawX, e.rawY)
                MotionEvent.ACTION_UP -> { touching = false; talking = false; capsuleVoice.end(); taps.cancel(); scheduleFade() }
                MotionEvent.ACTION_CANCEL -> { touching = false; talking = false; capsuleVoice.abort(); taps.cancel(); scheduleFade() }
            }
            return@setOnTouchListener true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true; setTucked(false, animate = false); snapAnim?.cancel(); snapAnim = null
                faceAnim?.cancel(); dot.face = 1f
                pending?.cancel(); taps.down(now, e.rawX, e.rawY); downX = e.rawX; downY = e.rawY; startX = dotParams.x; startY = dotParams.y; fadeJob?.cancel()
                longPress?.cancel()
                longPress = scope.launch {
                    delay(longPressTimeout)
                    if (taps.dragging || capsuleVoice.active) return@launch
                    // 长按到点：无论能不能说，这一下都不再算单击/双击
                    taps.cancel()
                    if (capsuleVoice.begin(dotParams.y, dot.height)) {
                        talking = true
                        dot.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> if (taps.move(e.rawX, e.rawY)) {
                longPress?.cancel()
                dotParams.x = startX + (e.rawX - downX).toInt(); dotParams.y = startY + (e.rawY - downY).toInt()
                runCatching { wm.updateViewLayout(dot, dotParams) }
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                longPress?.cancel()
                val wasDrag = taps.dragging
                when (taps.up(now)) {
                    TapClassifier.Click.Double -> { if (cardAdded) collapse(); scheduleFade() }
                    else -> taps.pendingUntil?.let { at ->
                        pending = scope.launch {
                            delay((at - now).coerceAtLeast(0) + 8)
                            if (taps.flush(at) == TapClassifier.Click.Single) { if (cardAdded) showControls(!controlsShown) else expand(withControls = true) }
                        }
                    }
                }
                if (wasDrag) snap() else scheduleFade()
            }
            MotionEvent.ACTION_CANCEL -> { touching = false; longPress?.cancel(); if (taps.dragging) snap() else scheduleFade(); taps.cancel() }
        }
        true
    }
}

/**
 * Snap to the nearest side; remember side and height ratio (survives rotation and restarts).
 * 松手后滑到边上：220ms 减速（Mika SNAP_MS 同值）。拖动本身就是逐事件挪窗口，松手这一小段延续同一种方式最顺。
 */
internal fun PhoneCapsule.Host.snap() {
    val dm = ctx.resources.displayMetrics
    val left = BallGeometry.centerX(dotParams.x, ballD, ballRoom) < dm.widthPixels / 2
    tuckAnim?.cancel(); tucked = false
    prefs.edit().putBoolean("left", left).apply()
    val toX = ballX(false)
    dotParams.y = dotParams.y.coerceIn(0, (dm.heightPixels - ballWin).coerceAtLeast(0))
    prefs.edit().putFloat("yRatio", dotParams.y.toFloat() / dm.heightPixels).apply()
    snapAnim?.cancel(); snapAnim = null
    val ms = OverlayMotion.duration(OverlayMotion.SNAP_MS, st.motion)
    if (ms > 0L && dotParams.x != toX) {
        snapAnim = android.animation.ValueAnimator.ofInt(dotParams.x, toX).apply {
            duration = ms; interpolator = decel
            addUpdateListener { v -> dotParams.x = v.animatedValue as Int; if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) } }
            start()
        }
    } else { dotParams.x = toX; runCatching { wm.updateViewLayout(dot, dotParams) } }
    scheduleFade()
}

internal fun PhoneCapsule.Host.overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
    w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    PixelFormat.TRANSLUCENT,
)

internal fun PhoneCapsule.Host.editText(hint: String) = EditText(ctx).apply {
    this.hint = hint; setTextColor(st.ink); setHintTextColor(st.ink3); textSize = 15f
    setPadding(px(16), 0, px(16), 0); gravity = Gravity.CENTER_VERTICAL
    background = glass.background(st.fill, px(CapsuleStyle.TOUCH_DP).toFloat())
    inputType = InputType.TYPE_CLASS_TEXT; isFocusable = true
}

internal fun PhoneCapsule.Host.toast(text: String) { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() }

internal fun PhoneCapsule.Host.dispose() {
    appearancePrefs.unregisterOnSharedPreferenceChangeListener(appearanceListener)
    tuckAnim?.cancel()
    capsuleVoice.abort()
    hideJob?.cancel()
    visibility.reset()
    if (controller.manual.active.value != null) controller.endManualTakeover()
    model.takeoverChanged(false)
    closePanel()
    // 服务要走了：不等收起动画，立即摘掉卡片窗口。
    morphAnim?.cancel(); liftAnim?.cancel(); faceAnim?.cancel(); snapAnim?.cancel()
    if (cardFrame.isAttachedToWindow) runCatching { wm.removeViewImmediate(cardFrame) }
    if (dotAdded) runCatching { wm.removeView(dot) }
    dotAdded = false
    scope.cancel()
}
