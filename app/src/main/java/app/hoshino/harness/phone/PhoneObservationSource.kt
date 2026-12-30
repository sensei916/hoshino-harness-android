// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.hoshino.harness.phone.ocr.OcrMerge
import app.hoshino.harness.phone.ocr.TreeQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.SWIPE_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.POLL_MS

internal fun PhoneSurface.service(): PhoneAccessibilityService = PhoneAccessibilityService.instance.value
    ?: throw PhoneUnavailable("accessibility", "Hoshino 的无障碍服务没有开启")

internal fun PhoneSurface.now(): Long = SystemClock.uptimeMillis()

internal suspend fun PhoneSurface.read(allowOcr: Boolean = true): ScreenSnapshot = withContext(Dispatchers.Default) {
    val raw = AccessibilityReader.read(service().windowsOn(displayId), width, height)
    var elements = raw.elements
    var ocrUsed = false
    var secure = false
    val verdict = TreeQuality.judge(elements, raw.rootMissing, false)
    val engine = if (allowOcr) ocr() else null
    if (allowOcr && verdict != TreeQuality.Verdict.Skip) {
        val frame = frame()
        if (frame != null) try {
            secure = FrameMath.isBlack(frame.width, frame.height) { x, y -> frame.getPixel(x, y) }
            if (!secure && engine?.ready == true) {
                val key = raw.hash to display?.latestStamp()?.seq
                val cached = ocrCache?.takeIf { it.first == key }?.second
                val lines = cached ?: engine.recognize(frame).also { ocrCache = key to it }
                elements = OcrMerge.merge(elements, lines, width, height)
                ocrUsed = true
            }
        } finally { frame.recycle() }
    }
    val stable = refs.assign(elements)
    val map = HashMap<String, AccessibilityNodeInfo>()
    stable.forEachIndexed { i, e -> raw.nodes.getOrNull(i)?.let { if (!e.ocr) map[e.ref] = it } }
    nodes = map
    ScreenSnapshot(
        snapshotId = UUID.randomUUID().toString(), packageName = raw.packageName, width = width, height = height,
        elements = stable, hash = raw.hash, overlayPackages = raw.overlayPackages, keyboardShown = raw.keyboardShown,
        ocrUsed = ocrUsed, secure = secure,
        density = (display?.dpi ?: context.resources.displayMetrics.densityDpi) / 160f,
    ).also { last = it }
}

/** Full-size frame of this display: own ImageReader for the agent display, accessibility screenshot for the main one. */
internal suspend fun PhoneSurface.frame(): Bitmap? {
    display?.let { return it.latestFrameBitmap() }
    return when (val shot = service().screenshot(displayId)) {
        is PhoneAccessibilityService.Shot.Ok -> shot.bitmap
        else -> null
    }
}

/** m2.18: if the user pulled the agent's app onto the main screen, wait until they leave it, then take it back. */
private suspend fun PhoneSurface.yieldToUser(): ActionOutcome? {
    val s = shell() ?: return null
    val pkg = agentPkg ?: return null
    if (display == null) return null
    var waiting = false
    var taskId = -1
    val start = now()
    while (true) {
        val agentTop = runCatching { s.topPackage(displayId) }.getOrNull()
        val mainTop = runCatching { s.topPackage(Display.DEFAULT_DISPLAY) }.getOrNull()
        when (SharedAppGuard.verdict(pkg, agentTop, mainTop, waiting)) {
            SharedAppGuard.Verdict.Fine -> return null
            SharedAppGuard.Verdict.UserHasIt -> {
                if (!waiting) { waiting = true; PhoneLedger.restore(context, s, pkg) }
                taskId = runCatching { s.topTaskId(Display.DEFAULT_DISPLAY) }.getOrDefault(taskId)
                if (now() - start > SharedAppGuard.MAX_WAIT_MS) return ActionOutcome(false, "user_using_app: the user has been using $pkg on the main screen for ${SharedAppGuard.MAX_WAIT_MS / 1000}s; Hoshino yielded and did not act. Wait (phone wait) and try again, or tell the user")
            }
            SharedAppGuard.Verdict.UserLeft -> {
                val moved = taskId >= 0 && runCatching { s.moveTask(taskId, displayId) }.getOrDefault(false)
                PhoneLedger.mute(context, s, pkg)
                return if (moved) null else ActionOutcome(false, "app_left_agent_display: the user used $pkg on the main screen and its task could not be moved back; open_app $pkg again")
            }
        }
        delay(SharedAppGuard.POLL_MS)
    }
}

/** Strict virtual-screen route. Exactly one node call, no key, clipboard or gesture fallback. */
internal fun PhoneSurface.dispatchNode(step: PhoneStep, target: UiElement, pkg: String, window: Int,
                          submit: (() -> Boolean) -> Boolean): Boolean {
    if (display == null || displayId <= 0) return false
    val n = nodes[target.ref] ?: return false
    val rect = android.graphics.Rect()
    if (!n.refresh() || n.windowId != window || !n.isVisibleToUser || n.isPassword || !n.isEnabled ||
        n.packageName?.toString() != pkg || n.viewIdResourceName != target.exactResourceId) return false
    n.getBoundsInScreen(rect)
    if (!rect.intersect(0,0,width,height) || rect.centerX() != target.px || rect.centerY() != target.py ||
        target.pixels != PxRect(rect.left, rect.top, rect.width(), rect.height()) ||
        !AccessibilityReader.matchesReviewedNode(n,target)) return false
    val args = Bundle()
    val action = when (step.kind) {
        StepKind.tap -> if (AccessibilityReader.canClick(n)) AccessibilityNodeInfo.ACTION_CLICK else return false
        StepKind.scroll -> if (!n.isScrollable) return false else if (step.direction == "down")
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        StepKind.type, StepKind.clear -> {
            if (!n.isFocused || !n.isEditable || step.enter) return false
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text.orEmpty())
            AccessibilityNodeInfo.ACTION_SET_TEXT
        }
        else -> return false
    }
    return submit { n.performAction(action, args) }
}

internal suspend fun PhoneSurface.perform(step: PhoneStep, target: UiElement?) = perform(step, target) { true }

internal suspend fun PhoneSurface.perform(step: PhoneStep, target: UiElement?, allowed: () -> Boolean): ActionOutcome = withContext(Dispatchers.Default) {
    if (yieldOnSharedApp && step.kind != StepKind.open_app && step.kind != StepKind.wait) yieldToUser()?.let { return@withContext it }
    val isTap = step.kind == StepKind.tap || step.kind == StepKind.long_press
    val node = if (isTap && TapGeometry.isPoint(step)) null else
        target?.ref?.let { nodes[it] }?.takeIf { runCatching { it.refresh() }.getOrDefault(false) }
    when (step.kind) {
        StepKind.tap, StepKind.long_press -> tap(step, target, node, allowed)
        StepKind.type -> typeStep(step, target, node, step.text.orEmpty(), step.enter)
        StepKind.clear -> typeStep(step, target, node, "", false)
        StepKind.scroll -> outcome(scroll(node, step.direction ?: "down"), "scroll")
        StepKind.swipe -> outcome(swipe(px(step.x!!), py(step.y!!), px(step.x2!!), py(step.y2!!), step.durationMs ?: SWIPE_MS), "swipe")
        StepKind.back -> outcome(key(KeyEvent.KEYCODE_BACK), "back")
        StepKind.key -> outcome(key(KEYS.getValue(step.key!!)), "key")
        StepKind.open_app -> openApp(step.app!!, step.cold, step.atlas)
        StepKind.wait -> ActionOutcome(true)
    }
}

internal suspend fun PhoneSurface.awaitChange(timeoutMs: Long): Boolean {
    service() // fails fast when accessibility is off; the event channel itself is process-wide (survives reconnects)
    return withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) { PhoneAccessibilityService.changesOn(displayId).first(); true } ?: false
}
