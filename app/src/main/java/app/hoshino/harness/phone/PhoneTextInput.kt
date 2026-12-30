// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import dev.hoshino.bridge.phone.shell.ClipSwap
import dev.hoshino.bridge.phone.shell.ShellText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TAP_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_QUIET_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.READBACK_CAP_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.PASTE_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.FOCUS_WAIT_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TYPE_AT_QUIET_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TYPE_AT_SETTLE_MS

/**
 * Input strategy (PH5, WP-2). A point with no field under it → [typeAt]. Otherwise the field (ref/target,
 * else the focused one) gets focus first, then [TypeFlow] writes and reads back, retrying once:
 * native field SET_TEXT → paste → keys; WebView field paste → keys → SET_TEXT (unverified).
 * The clipboard is borrowed through the helper only when the user's clip could be read (else untouched).
 * No field at all → `no_focus` (or, with the keyboard up, the unseen path as at a point).
 */
internal suspend fun PhoneSurface.typeStep(step: PhoneStep, target: UiElement?, node: AccessibilityNodeInfo?, text: String, enter: Boolean): ActionOutcome {
    val field = node?.let { editableIn(it) }
    val point = point(step, target)
    if (field == null && step.ref == null && step.target == null && step.x != null && step.y != null && point != null) {
        return typeAt(point.first, point.second, text, enter)
    }
    val f = field ?: focusedEditable()
    if (f == null) {
        if (display != null && keyboardUp()) return typeUnseen(text, enter, atPoint = false)
        return ActionOutcome(false, "${TypeFlow.NO_FOCUS}: no input field is focused; tap the field first")
    }
    return typeInto(f, text, enter)
}

/**
 * Typing at a point (Mika typeAt): tap it, let the screen settle; a focused field that shows up in the tree is
 * typed into as usual, otherwise (self-drawn field) paste/keys are sent to the focus and the screen text is
 * compared before/after. Nothing changed → `point_not_typed`.
 */
private suspend fun PhoneSurface.typeAt(x: Int, y: Int, text: String, enter: Boolean): ActionOutcome {
    val before = topPackage()
    if (!touch(x, y, TAP_MS)) return ActionOutcome(false, "${TypeFlow.POINT_NOT_TYPED}: the tap at that point failed")
    waitQuiet(TYPE_AT_QUIET_MS, TYPE_AT_SETTLE_MS)
    val after = topPackage()
    if (before != null && after != null && after != before) {
        return ActionOutcome(false, "${TypeFlow.POINT_NOT_TYPED}: the tap opened $after instead of an input field; nothing was typed")
    }
    focusedEditable()?.let { return typeInto(it, text, enter) }
    if (display == null) return ActionOutcome(false, "${TypeFlow.POINT_NOT_TYPED}: no input field took focus at that point")
    return typeUnseen(text, enter, atPoint = true)
}

private suspend fun PhoneSurface.typeInto(start: AccessibilityNodeInfo, text: String, enter: Boolean): ActionOutcome {
    var field = start
    val web = inWebView(field)
    // WebView editors only take paste/keys into the focused element: make sure the field holds focus first.
    if (!ensureFocus(field, web)) return ActionOutcome(false, "${TypeFlow.NO_FOCUS}: the input field did not take focus; tap it first")
    if (text.isEmpty()) return clearField(field, web)
    val io = object : TypeFlow.Io {
        override suspend fun setText(text: String): Boolean {
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        override suspend fun paste(text: String): TypeFlow.Paste = withBorrowedClip(text) { s ->
            val before = fieldTextOf(field)
            selectAll(field)
            val sent = field.performAction(AccessibilityNodeInfo.ACTION_PASTE) ||
                (display != null && runCatching { s.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) && s.injectCtrlKey(displayId, KeyEvent.KEYCODE_V) }.getOrDefault(false))
            // The app reads the clipboard asynchronously: keep ours until the field changed (or a short cap).
            if (sent) pollUntil(PASTE_WAIT_MS) { fieldTextOf(field) != before }
            sent
        }
        override suspend fun keys(text: String): TypeFlow.Keys {
            val s = shell() ?: return TypeFlow.Keys.Failed
            if (display == null) return TypeFlow.Keys.Failed
            if (!ShellText.typeable(text)) return TypeFlow.Keys.Unmappable
            if (!selectAll(field)) runCatching { s.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) }
            return keysResult(runCatching { s.injectText(displayId, text) }.getOrDefault(ShellText.TEXT_FAILED))
        }
        override suspend fun check(text: String): TypeFlow.Check {
            // m2.21：读回改为「显示了就立刻返回」，最多等 READBACK_MS（原来固定睡 150ms）。
            pollUntil(READBACK_MS) { shows(field, text) }
            if (shows(field, text)) return TypeFlow.Check.Shown
            // Some apps swap the input view when its content changes: follow the focused one.
            val now = focusedEditable()
            if (shows(now, text)) { field = now!!; return TypeFlow.Check.Shown }
            return TypeFlow.Check.NotShown
        }
    }
    val r = TypeFlow.run(io, text, web = web)
    if (!r.ok) return ActionOutcome(false, r.detail)
    if (enter) pressEnter(field)
    return ActionOutcome(true, r.detail)
}

/** Fields not in the tree (self-drawn): paste/keys go to whatever holds focus on our display; checked by screen text. */
private suspend fun PhoneSurface.typeUnseen(text: String, enter: Boolean, atPoint: Boolean): ActionOutcome {
    val s = shell() ?: return ActionOutcome(false, "helper_not_running")
    if (text.isEmpty()) {
        val ok = runCatching { s.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) && s.injectKey(displayId, KeyEvent.KEYCODE_DEL) }.getOrDefault(false)
        return ActionOutcome(ok, if (ok) "cleared_unverified" else "${TypeFlow.POINT_NOT_TYPED}: could not clear")
    }
    var beforeTexts = visibleTexts()
    var beforeHash = treeHash()
    var beforeFrame = frameSignature()
    val io = object : TypeFlow.Io {
        override suspend fun setText(text: String) = false
        override suspend fun paste(text: String): TypeFlow.Paste = withBorrowedClip(text) { sh ->
            runCatching { sh.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) }
            val sent = runCatching { sh.injectCtrlKey(displayId, KeyEvent.KEYCODE_V) }.getOrDefault(false)
            if (sent) pollUntil(PASTE_WAIT_MS) { FrameMath.differs(beforeFrame, frameSignature()) || treeHash() != beforeHash }
            sent
        }
        override suspend fun keys(text: String): TypeFlow.Keys {
            if (!ShellText.typeable(text)) return TypeFlow.Keys.Unmappable
            runCatching { s.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) }
            return keysResult(runCatching { s.injectText(displayId, text) }.getOrDefault(ShellText.TEXT_FAILED))
        }
        override suspend fun check(text: String): TypeFlow.Check {
            waitQuiet(READBACK_QUIET_MS, READBACK_CAP_MS)
            val texts = visibleTexts()
            val hash = treeHash()
            val frame = frameSignature()
            val result = when {
                TypeFlow.appeared(text, beforeTexts, texts) -> TypeFlow.Check.Shown
                hash != beforeHash || FrameMath.differs(beforeFrame, frame) -> TypeFlow.Check.Unverified
                else -> TypeFlow.Check.NotShown
            }
            beforeTexts = texts; beforeHash = hash; beforeFrame = frame
            return result
        }
    }
    val r = TypeFlow.run(io, text, unseen = true, atPoint = atPoint)
    if (!r.ok) return ActionOutcome(false, r.detail)
    if (enter) key(KeyEvent.KEYCODE_ENTER)
    return ActionOutcome(true, r.detail)
}

private suspend fun PhoneSurface.clearField(field: AccessibilityNodeInfo, web: Boolean): ActionOutcome {
    val ok = if (web) {
        // SET_TEXT("") would not reach a web editor: select everything and delete.
        val s = shell()
        fieldTextOf(field).isEmpty() || (s != null && display != null &&
            (selectAll(field) || runCatching { s.injectCtrlKey(displayId, KeyEvent.KEYCODE_A) }.getOrDefault(false)) &&
            runCatching { s.injectKey(displayId, KeyEvent.KEYCODE_DEL) }.getOrDefault(false))
    } else {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
    if (ok) pollUntil(READBACK_MS) { shows(field, "") }
    if (!ok || !shows(field, "")) return ActionOutcome(false, "${TypeFlow.READBACK_MISMATCH}: the field is not empty")
    return ActionOutcome(true, "cleared")
}

/**
 * Borrows the clipboard through the helper for one paste and always gives it back. When the helper cannot read
 * the user's clip it refuses ([TypeFlow.Paste.Unavailable]) and nothing on the clipboard was changed.
 * One paste at a time across all screens. The app itself never reads or writes the clipboard.
 */
private suspend fun PhoneSurface.withBorrowedClip(text: String, paste: suspend (IHoshinoPhoneShell) -> Boolean): TypeFlow.Paste {
    val s = shell() ?: return TypeFlow.Paste.Failed
    if (display == null) return TypeFlow.Paste.Failed
    return clipMutex.withLock {
        val code = runCatching { s.setClipText(text) }.getOrDefault(ClipSwap.CLIP_FAILED)
        // 0 = an older helper without this method: treat as unavailable, never as "set".
        if (code != ClipSwap.CLIP_SET) return@withLock if (code == ClipSwap.CLIP_FAILED) TypeFlow.Paste.Failed else TypeFlow.Paste.Unavailable
        PhoneLedger.borrowClipboard(context)
        try {
            if (paste(s)) TypeFlow.Paste.Done else TypeFlow.Paste.Failed
        } finally {
            runCatching { s.restoreClip() }
            PhoneLedger.returnClipboard(context)
        }
    }
}

private fun PhoneSurface.keysResult(code: Int) = when (code) {
    ShellText.TEXT_TYPED -> TypeFlow.Keys.Done
    ShellText.TEXT_FAILED -> TypeFlow.Keys.Failed
    // TEXT_UNMAPPABLE, or 0 from an older helper without injectText.
    else -> TypeFlow.Keys.Unmappable
}

private suspend fun PhoneSurface.ensureFocus(field: AccessibilityNodeInfo, web: Boolean): Boolean {
    if (refreshed(field)?.isFocused == true) return true
    // m2.21：拿到焦点即返回（轮询 50ms），不再固定睡 120ms。
    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    pollUntil(FOCUS_WAIT_MS) { refreshed(field)?.isFocused == true }
    if (refreshed(field)?.isFocused == true) return true
    field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    pollUntil(FOCUS_WAIT_MS) { refreshed(field)?.isFocused == true }
    if (refreshed(field)?.isFocused == true) return true
    if (!web) return true // native SET_TEXT works without focus; paste/keys are verified by read-back anyway
    // A web editor: tap its centre, which is what moves the DOM focus.
    val r = android.graphics.Rect().also(field::getBoundsInScreen)
    if (!r.isEmpty && display != null) { touch(r.centerX().coerceIn(0, width - 1), r.centerY().coerceIn(0, height - 1), TAP_MS); delay(FOCUS_WAIT_MS * 2) }
    return refreshed(field)?.isFocused == true || focusedEditable()?.let { inWebView(it) } == true
}

private fun PhoneSurface.refreshed(n: AccessibilityNodeInfo): AccessibilityNodeInfo? = n.takeIf { runCatching { it.refresh() }.getOrDefault(false) }

private fun PhoneSurface.selectAll(field: AccessibilityNodeInfo): Boolean {
    val len = fieldTextOf(field).length
    if (len == 0) return true
    val range = Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
    }
    return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range)
}

private fun PhoneSurface.fieldTextOf(n: AccessibilityNodeInfo): String {
    runCatching { n.refresh() }
    return if (AccessibilityReader.showingHint(n)) "" else n.text?.toString().orEmpty()
}

private fun PhoneSurface.pressEnter(field: AccessibilityNodeInfo) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    ) return
    key(KeyEvent.KEYCODE_ENTER)
}
