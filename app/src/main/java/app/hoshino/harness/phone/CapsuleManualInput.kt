// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import dev.hoshino.bridge.phone.shell.ShellText
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import app.hoshino.harness.phone.CapsuleMetrics.PASTE_SETTLE_MS

internal fun PhoneCapsule.Host.updateShowTakeover(on: Boolean) {
    if ((takeoverBar.visibility == View.VISIBLE) == on) return
    takeoverBar.visibility = if (on) View.VISIBLE else View.GONE
    steerRow.visibility = if (on) View.GONE else View.VISIBLE
    frameOverlay.visibility = if (on) View.VISIBLE else View.GONE
    if (on) attachMenuShown(false)
    if (!on) takeInput.setText("")
    // m2.26：接管有自己记住的大小（通常想看大一点）。
    if (cardAdded && !gestureOn && !morphing) applyModeSize()
}

/** 「接管」 makes the takeover sticky (no automatic hand-back); 「交还」 ends it. */
internal fun PhoneCapsule.Host.toggleTakeover() {
    val handoff = PhoneTakeover.of(ctx)
    if (handoff.pending.value != null) { handoff.choose(PhoneTakeover.Choice.Done); return }
    when (autoTakeover.button(System.currentTimeMillis())) {
        AutoTakeoverModel.Action.Begin -> if (!controller.beginManualTakeover()) { autoTakeover.beginFailed(); toast(takeoverRefusal()) }
        AutoTakeoverModel.Action.End -> { controller.endManualTakeover(); focusable(false); toast("已交还，AI 继续（已告诉它你改了什么）") }
        AutoTakeoverModel.Action.None -> toast("已保持接管：点「交还」前 AI 不会继续")
    }
    render(controller.state.value, approvals.value.size + questions.value.size, PhoneTakeover.of(ctx).pending.value, controller.manual.active.value != null)
}

internal fun PhoneCapsule.Host.takeoverRefusal() = if (PhoneTakeover.of(ctx).pending.value != null) "AI 正在请你处理一步，用上面的按钮" else "后台屏还没打开，暂时不能操作"

/**
 * 「自由操作」: a touch on the picture takes over at once (AI paused). Returns false when it cannot (no display,
 * the agent's own hand-over pending); then nothing is injected.
 */
internal fun PhoneCapsule.Host.touchTakeover(now: Long): Boolean {
    PhoneTakeover.of(ctx).pending.value?.let { return it.acceptsInput }
    if (autoTakeover.touchDown(now) == AutoTakeoverModel.Action.Begin && !controller.beginManualTakeover()) {
        autoTakeover.beginFailed(); toast(takeoverRefusal()); return false
    }
    autoJob?.cancel(); autoJob = null
    val active = controller.manual.active.value != null
    if (!active && now - lastTakeoverHint > 3_000) { lastTakeoverHint = now; toast("先点「接管」才能操作虚拟屏") }
    return active
}

internal fun PhoneCapsule.Host.touchReleased(now: Long) {
    autoTakeover.touchUp(now)
    scheduleAutoReturn()
}

/** Hands the display back to the AI after the idle time of an automatic takeover. */
internal fun PhoneCapsule.Host.scheduleAutoReturn() {
    autoJob?.cancel(); autoJob = null
    val at = autoTakeover.nextCheckAt() ?: return
    autoJob = scope.launch {
        delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16)
        if (autoTakeover.tick(System.currentTimeMillis()) == AutoTakeoverModel.Action.End) {
            controller.endManualTakeover(); focusable(false); toast("你停下了，AI 继续")
        } else scheduleAutoReturn()
    }
}

internal fun PhoneCapsule.Host.ensureTakeover(): Boolean {
    PhoneTakeover.of(ctx).pending.value?.let { return it.acceptsInput }
    val now = System.currentTimeMillis()
    if (controller.manual.active.value != null) { autoTakeover.activity(now); scheduleAutoReturn(); return true }
    val ok = touchTakeover(now)
    touchReleased(now)
    return ok
}

// ---------- user input while taken over ----------

internal fun PhoneCapsule.Host.inject(kind: ManualTakeover.Input, call: suspend (IHoshinoPhoneShell, Int) -> Boolean) {
    scope.launch { if (!controller.manualInput(kind, call)) toast("没有送达后台屏") }
}

internal fun PhoneCapsule.Host.sendKey(code: Int) { if (ensureTakeover()) inject(ManualTakeover.Input.Key) { sh, id -> sh.injectKey(id, code) } }

/** Printable text key by key; anything else (e.g. Chinese) through the helper's borrowed clipboard + Ctrl+V. */
internal fun PhoneCapsule.Host.sendTakeoverText() {
    val text = takeInput.text?.toString().orEmpty()
    if (text.isEmpty() || !ensureTakeover()) return
    takeInput.setText("")
    inject(ManualTakeover.Input.Text) { sh, id ->
        if (ShellText.typeable(text) && sh.injectText(id, text) == ShellText.TEXT_TYPED) true
        else if (text.length > ShellText.MAX_CHARS || sh.setClipText(text) != 1) false
        else try { sh.injectCtrlKey(id, KeyEvent.KEYCODE_V).also { delay(PASTE_SETTLE_MS) } } finally { runCatching { sh.restoreClip() } }
    }
}

/**
 * Picture touches. One finger: operates the agent display at any time (自由操作 takes over automatically on the
 * first touch); two fingers: the stage root ([CapsuleStageRoot]) cancels this stroke and resizes the whole card
 * (m2.26), never injected. Mapping goes through [PreviewTransform], the same transform the picture is drawn with.
 */
internal fun PhoneCapsule.Host.installPreviewTouch() {
    previewBox.setOnTouchListener { _, e ->
        val disp = controller.display.value
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinching = false
                stroking = false
                val hit = disp?.let { transform(it).toDisplay(e.x, e.y) }
                if (hit != null && touchTakeover(System.currentTimeMillis())) {
                    strokeDisplay = disp.displayId
                    strokeGeneration = disp.generation
                    strokeX.clear(); strokeY.clear(); strokeT.clear()
                    strokeDown = e.eventTime; strokeMoved = 0f; strokeStartX = e.x; strokeStartY = e.y
                    strokeX += hit.first; strokeY += hit.second; strokeT += 0L
                    stroking = true
                } else if (hit != null) autoTakeover.touchUp(System.currentTimeMillis())
                touchCounted = hit != null
            }
            MotionEvent.ACTION_POINTER_DOWN -> stroking = false
            MotionEvent.ACTION_MOVE -> if (stroking && !pinching && disp != null) {
                for (h in 0 until e.historySize) addPoint(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalEventTime(h), disp)
                addPoint(e.x, e.y, e.eventTime, disp)
            }
            MotionEvent.ACTION_UP -> {
                if (stroking && !pinching && disp != null && disp.displayId == strokeDisplay &&
                    disp.generation == strokeGeneration) {
                    addPoint(e.x, e.y, e.eventTime, disp)
                    finishStroke(e.eventTime - strokeDown)
                }
                stroking = false
                if (touchCounted) { touchCounted = false; touchReleased(System.currentTimeMillis()) }
            }
            MotionEvent.ACTION_CANCEL -> {
                stroking = false
                if (touchCounted) { touchCounted = false; touchReleased(System.currentTimeMillis()) }
            }
        }
        true
    }
}

internal fun PhoneCapsule.Host.transform(d: AgentDisplay) = PreviewTransform(d.width, d.height, previewBox.width, previewBox.height)

internal fun PhoneCapsule.Host.addPoint(vx: Float, vy: Float, time: Long, disp: AgentDisplay) {
    strokeMoved = maxOf(strokeMoved, hypot(vx - strokeStartX, vy - strokeStartY))
    val (x, y) = transform(disp).toDisplayClamped(vx, vy)
    strokeX += x; strokeY += y; strokeT += time - strokeDown
}

internal fun PhoneCapsule.Host.finishStroke(durationMs: Long) {
    stroking = false
    val x0 = strokeX.first(); val y0 = strokeY.first()
    when (PreviewGeometry.classify(strokeMoved, durationMs, touchSlop.toFloat())) {
        PreviewGeometry.Gesture.Tap -> inject(ManualTakeover.Input.Tap) { sh, id -> sh.injectTap(id, x0, y0) }
        PreviewGeometry.Gesture.LongPress -> {
            val hold = durationMs.coerceIn(PreviewGeometry.LONG_PRESS_MS, PreviewGeometry.MAX_STROKE_MS)
            inject(ManualTakeover.Input.LongPress) { sh, id -> sh.injectStroke(id, intArrayOf(x0, x0), intArrayOf(y0, y0), longArrayOf(0, hold)) }
        }
        PreviewGeometry.Gesture.Swipe -> {
            val (xs, ys, ts) = PreviewGeometry.thinStroke(strokeX.toIntArray(), strokeY.toIntArray(), strokeT.toLongArray())
            inject(ManualTakeover.Input.Swipe) { sh, id -> sh.injectStroke(id, xs, ys, ts) }
        }
    }
}
