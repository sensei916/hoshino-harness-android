// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.content.Context
import android.graphics.Bitmap
import android.view.Display
import android.view.KeyEvent
import app.hoshino.harness.phone.ocr.PhoneOcr
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TAP_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TREE_RECHECK_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.EVENT_RECHECK_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.RESTART_COLD
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.RESTART_WARM
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.LONG_PRESS_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.SWIPE_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.SWIPE_POINTS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PLACEMENT_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PLACEMENT_POLL_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_QUIET_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_CAP_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PASTE_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.POLL_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.FOCUS_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TYPE_AT_QUIET_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TYPE_AT_SETTLE_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.WEB_VIEW

/**
 * [PhonePort] on one display: the agent's virtual display (normal case) or the main display (only used for
 * reading the user's own screen, CU5). Reading goes through [AccessibilityReader] + [RefStabilizer] and, when
 * the tree is thin, open-source OCR on the display's own frame. Actions prefer the accessibility node
 * (click / set text / scroll); points and keys are injected by the helper into our own display only.
 * There is no jitter, curve or "human-like" delay (PL4): gestures are straight, with fixed functional timings.
 */
class AndroidPhoneScreen(
    context: Context,
    displayId: Int,
    shell: () -> IHoshinoPhoneShell?,
    display: AgentDisplay?,
    ocr: () -> PhoneOcr?,
    val refs: RefStabilizer = RefStabilizer(),
    yieldOnSharedApp: Boolean = false,
) : PhonePort {
    private val implementation = PhoneSurface(context, displayId, shell, display, ocr, refs, yieldOnSharedApp, CLIP_MUTEX)
    val last: ScreenSnapshot? get() = implementation.last
    override fun now(): Long = implementation.now()
    override suspend fun read(): ScreenSnapshot = implementation.read()
    internal suspend fun treeOnly(): ScreenSnapshot = implementation.read(allowOcr = false)
    /** Full-size frame of this display: own ImageReader for the agent display, accessibility screenshot for the main one. */
    suspend fun frame(): Bitmap? = implementation.frame()
    /** Strict virtual-screen route. Exactly one node call, no key, clipboard or gesture fallback. */
    internal fun dispatchNode(step: PhoneStep, target: UiElement, pkg: String, window: Int,
                              submit: (() -> Boolean) -> Boolean): Boolean = implementation.dispatchNode(step, target, pkg, window, submit)
    override suspend fun perform(step: PhoneStep, target: UiElement?) = implementation.perform(step, target)
    internal suspend fun perform(step: PhoneStep, target: UiElement?, allowed: () -> Boolean): ActionOutcome = implementation.perform(step, target, allowed)
    override suspend fun awaitChange(timeoutMs: Long): Boolean = implementation.awaitChange(timeoutMs)
    /**
     * A-1 (WP-1): tree hash and frame signature are taken and the event subscription is live before [block] acts; the
     * wait then follows [ChangeWait] against that baseline. Mika's verified()/withEventClock, with the tree hash only
     * recomputed when events arrived (or every [TREE_RECHECK_MS]) so polling stays cheap.
     */
    override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T = implementation.watch(block)
    override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean = implementation.waitQuiet(quietMs, timeoutMs)

    companion object {
        const val TAP_MS = 60L
        /** A-1: the tree hash is recomputed when events arrived, and at least this often anyway. */
        const val TREE_RECHECK_MS = 400L
        /** Expectation waits re-read the screen at least this often even without an event (changes without events). */
        const val EVENT_RECHECK_MS = 750L
        /** IHoshinoPhoneShell.restartApp results (PhoneShellService.RESTART_*). */
        const val RESTART_COLD = 10
        const val RESTART_WARM = 11
        /** Long enough for every launcher/app to see a long press. */
        const val LONG_PRESS_MS = 650L
        const val SWIPE_MS = 350L
        const val SWIPE_POINTS = 12
        const val PLACEMENT_WAIT_MS = 1500L
        const val PLACEMENT_POLL_MS = 50L
        const val READBACK_MS = 150L
        const val READBACK_QUIET_MS = 300L
        const val READBACK_CAP_MS = 1_500L
        /** Mika waits up to 1.5 s for the app to read the clipboard before restoring it. */
        const val PASTE_WAIT_MS = 1_500L
        const val POLL_MS = 20L
        const val FOCUS_WAIT_MS = 120L
        const val TYPE_AT_QUIET_MS = 300L
        const val TYPE_AT_SETTLE_MS = 1_500L
        const val WEB_VIEW = "android.webkit.WebView"
        /** One clipboard borrow at a time across every screen. */
        private val CLIP_MUTEX = Mutex()
    }
}

internal fun PhoneSurface.key(code: Int): Boolean {
    val s = shell()
    if (display != null && s != null) return runCatching { s.injectKey(displayId, code) }.getOrDefault(false)
    if (displayId == Display.DEFAULT_DISPLAY && code == KeyEvent.KEYCODE_BACK) return service().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    return false
}

class PhoneUnavailable(val code: String, message: String) : Exception(message)
