// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.withTimeoutOrNull
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TAP_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.LONG_PRESS_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.SWIPE_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.SWIPE_POINTS

// ---------- actions ----------

internal fun PhoneSurface.outcome(ok: Boolean, what: String) = ActionOutcome(ok, if (ok) null else "$what failed")

internal fun PhoneSurface.point(step: PhoneStep, target: UiElement?) = TapGeometry.point(step, target, width, height)

internal fun PhoneSurface.px(v: Int) = TapGeometry.pixel(v, width)

internal fun PhoneSurface.py(v: Int) = TapGeometry.pixel(v, height)

internal suspend fun PhoneSurface.tap(
    step: PhoneStep, target: UiElement?, node: AccessibilityNodeInfo?, allowed: () -> Boolean,
): ActionOutcome {
    if (display == null || displayId <= 0 || display.displayId != displayId)
        return ActionOutcome(false, "no agent display")
    val (x, y) = point(step, target) ?: return ActionOutcome(false, "missing tap point")
    val hold = step.kind == StepKind.long_press || step.retry == TapRoute.Hold
    if (target != null && !target.ocr && !TapGeometry.isPoint(step)) {
        // Providers may invalidate a node between resolving the ref and dispatch. Only re-read on that path.
        val live = node ?: run {
            val previous = last
            val fresh = read()
            if (fresh.packageName != previous?.packageName || fresh.byRef(target.ref) != target) null
            else nodes[target.ref]
        } ?: return ActionOutcome(false, "tap target changed")
        val bounds = android.graphics.Rect().also(live::getBoundsInScreen)
        if (live.windowId != target.windowId || live.viewIdResourceName != target.exactResourceId ||
            !live.isVisibleToUser || !bounds.contains(x, y))
            return ActionOutcome(false, "tap target changed")
        val action = if (hold) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val receiver = if (step.retry == null) runCatching { AccessibilityReader.actionNode(live, x, y, hold) }.getOrNull() else null
        if (receiver != null && allowed() && runCatching { receiver.performAction(action) }.getOrDefault(false))
            return ActionOutcome(true, tapRoute = TapRoute.Node)
    }
    val duration = if (hold) LONG_PRESS_MS else TAP_MS
    val route = sendTouch(x, y, duration, step.retry == TapRoute.Gesture, allowed)
        ?: return ActionOutcome(false, "${step.kind} not delivered")
    return ActionOutcome(true, tapRoute = route)
}

internal suspend fun PhoneSurface.touch(x: Int, y: Int, holdMs: Long) = sendTouch(x, y, holdMs, false) { true } != null

private suspend fun PhoneSurface.sendTouch(x: Int, y: Int, holdMs: Long, gesture: Boolean, allowed: () -> Boolean): TapRoute? {
    if (display == null || displayId <= 0 || displayId != display.displayId) return null
    val s = shell()
    val hold = holdMs > TAP_MS
    if (!gesture && s != null && allowed()) {
        val ok = runCatching {
            if (!hold) s.injectTap(displayId, x, y)
            else s.injectStroke(displayId, intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, holdMs))
        }.getOrDefault(false)
        if (ok) return if (hold) TapRoute.Hold else TapRoute.Point
    }
    if (!allowed()) return null
    val sent = withTimeoutOrNull(holdMs + 500) {
        PhoneAccessibilityService.instance.value?.dispatchTap(displayId, x.toFloat(), y.toFloat(), holdMs)
            ?: PhoneAccessibilityService.Delivery.Rejected
    }
    if (sent == PhoneAccessibilityService.Delivery.Completed) return if (hold) TapRoute.Hold else TapRoute.Gesture
    // Rejection happens before DOWN. A cancelled or timed-out gesture may already have reached the app.
    if (sent == PhoneAccessibilityService.Delivery.Rejected && gesture && s != null && allowed() &&
        runCatching { s.injectStroke(displayId, intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, holdMs)) }.getOrDefault(false))
        return TapRoute.Gesture
    return null
}

internal suspend fun PhoneSurface.swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
    val s = shell()
    if (display != null && s != null) {
        val n = SWIPE_POINTS
        val xs = IntArray(n) { x1 + (x2 - x1) * it / (n - 1) }
        val ys = IntArray(n) { y1 + (y2 - y1) * it / (n - 1) }
        val ts = LongArray(n) { durationMs * it / (n - 1) }
        if (runCatching { s.injectStroke(displayId, xs, ys, ts) }.getOrDefault(false)) return true
    }
    return service().swipe(displayId, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMs)
}

internal suspend fun PhoneSurface.scroll(node: AccessibilityNodeInfo?, direction: String): Boolean {
    val forward = direction == "down" || direction == "right"
    val scrollable = node?.let { ancestorOrSelf(it) { n -> n.isScrollable } } ?: largestScrollable()
    if (scrollable != null) {
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (scrollable.performAction(action)) return true
    }
    val cx = width / 2
    val cy = height / 2
    val d = height / 3
    val dx = width / 3
    return when (direction) {
        "down" -> swipe(cx, cy + d / 2, cx, cy - d / 2, SWIPE_MS)
        "up" -> swipe(cx, cy - d / 2, cx, cy + d / 2, SWIPE_MS)
        "right" -> swipe(cx + dx / 2, cy, cx - dx / 2, cy, SWIPE_MS)
        else -> swipe(cx - dx / 2, cy, cx + dx / 2, cy, SWIPE_MS)
    }
}

private fun PhoneSurface.largestScrollable(): AccessibilityNodeInfo? = nodes.values.filter { it.isScrollable }
    .maxByOrNull { n -> android.graphics.Rect().also(n::getBoundsInScreen).let { it.width().toLong() * it.height() } }
