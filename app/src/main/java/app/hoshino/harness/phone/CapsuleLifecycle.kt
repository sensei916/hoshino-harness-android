// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.SurfaceTexture
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.inputmethod.EditorInfo
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import app.hoshino.harness.phone.PhoneCapsule.Approval
import app.hoshino.harness.phone.PhoneCapsule.RenderKey
import app.hoshino.harness.phone.PhoneCapsule.Question

internal fun PhoneCapsule.Host.start() {
    appearancePrefs.registerOnSharedPreferenceChangeListener(appearanceListener)
    installDrag()
    installPanelDrag()
    installPreviewTouch()
    scope.launch { controller.guide.collect { previewBox.invalidate() } }
    installStage()
    fallbackView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyFallbackMatrix() }
    liveView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            val s = Surface(st)
            liveSurface = s
            val d = bound
            if (d != null && !usingFallback && !d.attachPreview(s)) useFallback(d)
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            liveSurface?.let { s -> if (!usingFallback) bound?.detachPreview(s); s.release() }
            liveSurface = null
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
    }
    for (field in listOf(input, takeInput)) field.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) focusable(true); false }
    input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { submit(); true } else false }
    // 键盘收起后再按返回：放开焦点（卡片回原位，点外部又能收起）。
    for (field in listOf(input, takeInput)) field.setOnKeyListener { _, code, e -> if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && typing) { focusable(false); true } else false }
    input.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun afterTextChanged(s: android.text.Editable?) = updateSendButton()
    })
    card.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) onCardLaidOut() }
    cardFrame.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        // Android 14+ 舞台不动：以它真实的屏幕位置（系统可能偏移悬浮窗）为准换算卡片坐标。10–13 以自己设的窗口位置为准。
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        if (alwaysFull && cardFrame.isAttachedToWindow && (loc[0] != originX || loc[1] != originY) && !morphing) { originX = loc[0]; originY = loc[1]; layoutCard() }
    }
    // m2.27：选附件的挂起状态由 CapsulePickFlow 驱动；结果是持久化的 StateFlow（进程被杀重建后也能取回）。
    CapsuleAttachInbox.load(ctx)
    scope.launch { CapsuleAttachInbox.changes.collect { applyPickState() } }
    scope.launch { CapsuleAttachInbox.pending.collect { r -> if (r != null) CapsuleAttachInbox.consume(ctx)?.let { attachResult(it) } } }
    takeInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { sendTakeoverText(); true } else false }
    if (android.os.Build.VERSION.SDK_INT >= 30) cardFrame.setOnApplyWindowInsetsListener { _, insets ->
        val ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
        if (typing && ime > 0) slideForIme(imeTarget(ime))
        insets
    }
    scope.launch { runCatching { Hoshino.client.events.collect(::onEvent) } }
    scope.launch {
        // Visibility is driven separately (debounced); render only when what is drawn changes.
        combine(controller.state, approvals, questions, PhoneTakeover.of(ctx).pending, controller.manual.active) { s, a, q, t, m ->
            RenderKey(s, a.size + q.size + (if (t != null) 1 else 0), t, a.firstOrNull()?.id, q.firstOrNull()?.id, m != null)
        }.distinctUntilChanged().collect { k -> render(k.state, k.count, k.takeover, k.manual) }
    }
    scope.launch {
        combine(controller.state, approvals, questions, PhoneTakeover.of(ctx).pending, foreground) { _, _, _, _, _ -> Unit }
            .collect { refreshVisibility() }
    }
    scope.launch {
        controller.manual.active.collect { m ->
            if (m == null) { autoTakeover.ended(); autoJob?.cancel(); autoJob = null }
            else autoTakeover.startedElsewhere(System.currentTimeMillis())
            model.takeoverChanged(m != null)
            if (m != null && dotAdded && !cardAdded) expand()
            refreshVisibility()
        }
    }
    scope.launch { controller.orientationMode.collect { m -> orientationButtons.forEach { (k, b) -> b.setTextColor(if (k == m) st.accent else st.ink2); b.typeface = android.graphics.Typeface.create("sans-serif-medium", if (k == m) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) } } }
    scope.launch { runCatching { Hoshino.client.sessions.collect { refreshVisibility() } } }
    scope.launch { combine(app.hoshino.harness.core.McpPreview.pinned, app.hoshino.harness.core.McpPreview.liveSource) { pin, live -> pin ?: live }.distinctUntilChanged().collect {
        applyChatMode()
        bindPreview()
    } }
    // Collecting keeps DeviceState re-reading while "screen on but keyguard still up", so the ball comes back after unlock.
    scope.launch { device.locked.collect { refreshVisibility() } }
    scope.launch { PhoneConsent.of(ctx).state.collect { refreshVisibility() } }
    scope.launch { tuckSetting.on.collect { on -> if (!on) setTucked(false) else scheduleFade() } }
    scope.launch { ballMode.mode.collect { refreshVisibility() } }
    scope.launch { controller.state.collect { s -> if (s.status != PhoneTaskState.Status.Idle) lastPhoneAt = System.currentTimeMillis() else if (lastPhoneAt != null) lastPhoneAt = System.currentTimeMillis() } }
    // m2.9.2: rebind (and resize the window to the new aspect) whenever the display turns portrait ⇄ landscape.
    scope.launch {
        var shapeJob: Job? = null
        controller.display.collect { d ->
            shapeJob?.cancel()
            bindPreview()
            applyChatMode()
            shapeJob = d?.let { disp -> scope.launch { disp.shape.collect { shapeChanged(disp) } } }
        }
    }
}

internal fun PhoneCapsule.Host.foreground(pkg: String?) { if (pkg != null) foreground.value = pkg; refreshVisibility() }

internal fun PhoneCapsule.Host.onEvent(e: HarnessEvent) {
    if (chatLog.onEvent(e) && cardAdded && e.sessionId == currentSid() && controller.display.value == null) card.post { renderChat() }
    when (e) {
        is HarnessEvent.ApprovalRequested -> approvals.value = approvals.value + Approval(e.sessionId, e.id, e.title, e.command, e.oneShot)
        is HarnessEvent.ApprovalResolved -> approvals.value = approvals.value.filterNot { it.id == e.id }
        is HarnessEvent.QuestionAsked -> questions.value = questions.value + Question(e.sessionId, e.id, e.question, e.options.map { it.label })
        is HarnessEvent.QuestionAnswered -> questions.value = questions.value.filterNot { it.id == e.id }
        else -> Unit
    }
}

internal fun PhoneCapsule.Host.turnRunning(): Boolean {
    val sid = controller.state.value.sessionId ?: return false
    return runCatching { Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true }.getOrDefault(false)
}
