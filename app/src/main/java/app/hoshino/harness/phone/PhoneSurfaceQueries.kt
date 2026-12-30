// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.POLL_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.WEB_VIEW

internal suspend fun PhoneSurface.pollUntil(capMs: Long, done: () -> Boolean) {
    val deadline = now() + capMs
    while (now() < deadline && !runCatching(done).getOrDefault(false)) delay(POLL_MS)
}

internal fun PhoneSurface.inWebView(n: AccessibilityNodeInfo) = ancestorOrSelf(n) { it.className?.toString() == WEB_VIEW } != null

internal fun PhoneSurface.keyboardUp(): Boolean = service().windowsOn(displayId).any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

internal fun PhoneSurface.topPackage(): String? = runCatching { AccessibilityReader.topPackage(service().windowsOn(displayId)) }.getOrNull()

internal fun PhoneSurface.treeHash(): Long = runCatching { AccessibilityReader.hash(service().windowsOn(displayId)) }.getOrDefault(0L)

internal fun PhoneSurface.visibleTexts(): List<String> = runCatching { AccessibilityReader.read(service().windowsOn(displayId), width, height).texts }.getOrDefault(emptyList())

/** Luma grid of the newest agent-display frame, read in place (no full-size copy); null without a picture. */
internal fun PhoneSurface.frameSignature(): IntArray? = display?.frameSignature()

internal fun PhoneSurface.shows(n: AccessibilityNodeInfo?, text: String): Boolean {
    n ?: return false
    if (!runCatching { n.refresh() }.getOrDefault(false)) return false
    val shown = AccessibilityReader.fieldText(n) ?: return false
    return if (text.isEmpty()) shown.isEmpty() else shown.replace("\u00a0", " ").contains(text.trim().take(64))
}

internal fun PhoneSurface.editableIn(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    if (n.isEditable) return n
    return descendant(n) { it.isEditable }
}

internal fun PhoneSurface.focusedEditable(): AccessibilityNodeInfo? {
    for (w in AccessibilityReader.contentWindows(service().windowsOn(displayId))) {
        val focused = runCatching { w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: continue
        if (focused.isEditable) return focused
        descendant(focused) { it.isFocused && it.isEditable }?.let { return it }
    }
    return null
}
