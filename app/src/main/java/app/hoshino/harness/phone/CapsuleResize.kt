// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.hoshino.harness.phone.CapsuleMetrics.FLING_DOWN_DP

// ---------- panel size and position (m2.26: one stage window, card moved / resized inside it) ----------

internal fun PhoneCapsule.Host.sourceSize(): Pair<Int, Int> {
    val disp = controller.display.value
    return if (disp != null) disp.width to disp.height
    else ctx.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) to maxOf(it.widthPixels, it.heightPixels) }
}

internal fun PhoneCapsule.Host.currentOrientation(): DisplayOrientation = sourceSize().let { (w, h) -> OrientationPolicy.of(w, h) }

/** 「恢复默认大小」：清掉当前模式记住的尺寸。 */
internal fun PhoneCapsule.Host.resetSize() {
    prefs.edit().remove(CapsuleSize.prefKey(sizeMode(), landscape())).apply()
    val dm = ctx.resources.displayMetrics
    val (w, h) = CapsuleSize.default(dm.widthPixels, dm.heightPixels, dm.density, sizeMode(), landscape())
    applySize(w, h)
    card.post { onCardLaidOut(); savePosition() }
}

internal fun PhoneCapsule.Host.showControls(on: Boolean) {
    // m2.25：控制行常驻（有虚拟屏/任务时），这里只开合「更多」。m2.26：卡片放不下时自己长高（CardColumn），不再缩画面。
    controlsShown = on
    moreScroll.visibility = if (on) View.VISIBLE else View.GONE
    if (on) focusable(false)
}

internal fun PhoneCapsule.Host.placePanel() {
    val dm = ctx.resources.displayMetrics
    val savedX = prefs.getFloat("cardX", Float.NaN)
    val savedY = prefs.getFloat("cardY", Float.NaN)
    // m2.25 及以前存的是窗口位置（卡片 − 阴影边）。
    val oldX = prefs.getInt("panelX", -1); val oldY = prefs.getInt("panelY", -1)
    cardX = if (!savedX.isNaN()) savedX else if (oldX >= 0) (oldX + cardRoom).toFloat() else (dm.widthPixels - cardW) / 2f
    cardY = if (!savedY.isNaN()) savedY else if (oldY >= 0) (oldY + cardRoom).toFloat() else dm.heightPixels / 8f
    clampPanel()
}

internal fun PhoneCapsule.Host.clampPanel() {
    val dm = ctx.resources.displayMetrics
    val b = cardScreenBox()
    val (x, y) = CapsuleSize.clampPosition(cardX, b.t, b.w, b.h, dm.widthPixels, dm.heightPixels, edge)
    cardX = x; cardY = y + imeLift
    layoutCard()
}

internal fun PhoneCapsule.Host.savePosition() {
    clampPanel()
    prefs.edit().putFloat("cardX", cardX).putFloat("cardY", cardY).apply()
}

/** 手势结束：位置 + 当前模式的尺寸一起记住（按模式、横竖屏分开）。 */
internal fun PhoneCapsule.Host.saveSize() {
    prefs.edit().putString(CapsuleSize.prefKey(sizeMode(), landscape()), CapsuleSize.encode(cardW, cardH)).apply()
    savePosition()
}

/**
 * Title bar and border (the card's padding): drag moves the card inside the stage (translation only, m2.26 —
 * no per-event window move any more); single tap toggles 「更多」; double tap or a downward fling minimizes
 * (swallowed into the ball). The single tap waits for the double-tap timeout.
 */
internal fun PhoneCapsule.Host.installPanelDrag() {
    val taps = TapClassifier(touchSlop.toFloat(), doubleTapTimeout)
    var downX = 0f; var downY = 0f; var startX = 0f; var startY = 0f
    var pending: Job? = null
    var vt: VelocityTracker? = null
    val flingPx = FLING_DOWN_DP * dp
    val listener = View.OnTouchListener { _, e ->
        val now = e.eventTime
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pending?.cancel(); taps.down(now, e.rawX, e.rawY); downX = e.rawX; downY = e.rawY; startX = cardX; startY = cardY
                vt?.recycle(); vt = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (taps.move(e.rawX, e.rawY)) {
                    if (!gestureOn) stageFullOn()
                    cardX = startX + (e.rawX - downX); cardY = startY + (e.rawY - downY)
                    layoutCard()
                }
            }
            MotionEvent.ACTION_UP -> {
                vt?.addMovement(e)
                val wasDrag = taps.dragging
                val vy = vt?.let { it.computeCurrentVelocity(1000); it.yVelocity } ?: 0f
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                // 往下一甩：从当前位置吸进球里；位置不保存（下次仍在按下前的位置打开）。
                if (wasDrag && vy > flingPx && vy > 2 * kotlin.math.abs(vx) && e.rawY - downY > 24 * dp) {
                    taps.cancel(); collapse(); return@OnTouchListener true
                }
                when (taps.up(now)) {
                    TapClassifier.Click.Double -> collapse()
                    else -> taps.pendingUntil?.let { at ->
                        pending = scope.launch {
                            delay((at - now).coerceAtLeast(0) + 8)
                            if (taps.flush(at) == TapClassifier.Click.Single) showControls(!controlsShown)
                        }
                    }
                }
                if (wasDrag) { savePosition(); stageSettle() }
            }
            MotionEvent.ACTION_CANCEL -> { vt?.recycle(); vt = null; if (taps.dragging) { savePosition(); stageSettle() }; taps.cancel() }
        }
        true
    }
    header.setOnTouchListener(listener)
    card.setOnTouchListener(listener)
}

/** 四角拖动 / 双指捏合 / 点卡片外（[CapsuleStageRoot]）。 */
internal fun PhoneCapsule.Host.installStage() {
    var start = Box(0f, 0f, 0f, 0f)
    var corner = CapsuleSize.Corner.BottomRight
    val dm = ctx.resources.displayMetrics
    fun apply(b: Box) {
        cardX = b.l; cardY = b.t + imeLift
        applySize(b.w.toInt(), b.h.toInt())
        autoTakeover.activity(System.currentTimeMillis())
    }
    cardFrame.listener = object : CapsuleStageRoot.Listener {
        override fun cardBox(): Box? = if (!cardAdded || morphing || hiddenForPick) null else cardLocalBox()
        override fun onResizeStart(c: CapsuleSize.Corner) {
            corner = c
            // 起点用用户设定的高度（不是自动长高后的），拖动跟手不跳。
            start = Box.of(cardX, cardY - imeLift, cardW.toFloat(), cardH.toFloat())
            stageFullOn(); grips.active = c
        }
        override fun onResize(dx: Float, dy: Float) =
            apply(CapsuleSize.resizeByCorner(start, corner, dx, dy, sizeLimits(), dm.widthPixels, dm.heightPixels, edge))
        override fun onPinchStart() {
            start = Box.of(cardX, cardY - imeLift, cardW.toFloat(), cardH.toFloat())
            stageFullOn(); grips.all = true
        }
        override fun onPinch(scale: Float) = apply(CapsuleSize.pinch(start, scale, sizeLimits(), dm.widthPixels, dm.heightPixels, edge))
        override fun onResizeEnd() {
            grips.active = null; grips.all = false
            saveSize(); stageSettle()
        }
        override fun onOutside() {
            // 打字时点键盘也算「外面」；选附件、粘性接管时不收。
            if (typing || hiddenForPick || !cardAdded || morphing) return
            if (controller.manual.active.value != null && autoTakeover.mode != AutoTakeoverModel.Mode.Auto) return
            collapse()
        }
    }
}
