package app.hoshino.harness.phone

import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import app.hoshino.harness.phone.PhoneTrace.Phase
import app.hoshino.harness.phone.PhoneController.Companion.IDLE_MS

internal fun PhoneLane.stop(sessionId: String?, why: String, dispatchId: String? = null) {
    if(laneId==1)pool.others().forEach { it.stop(sessionId,why,dispatchId) }
    if(sessionId==null) {
        dispatches.stopAll(why)
        liveStream.clear()
        stopTicks.update { it + 1 }
    }
    val sid = sessionId ?: owner ?: return
    val matched = dispatches.stop(sid, why, dispatchId)
    stopTicks.update { it + 1 }
    if (dispatchId != null && !matched) return
    trace.mark(Phase.STOP)
    guide.value = null
    grants.clear()
    _state.update { if (it.sessionId == sid) it.copy(status = PhoneTaskState.Status.Idle, reason = why) else it }
    PhoneTakeover.of(context).stop(sid)
}

internal fun PhoneLane.release(sessionId: String?) {
    if (sessionId != null && owner != null && owner != sessionId && _state.value.status == PhoneTaskState.Status.Working) return
    guide.value = null
    lastImage = null
    owner = null
    sessionId?.let(unlockGate::forget)
    sessionId?.let(appNotes::forget)
    shown.clear()
    grants.clear()
    screen = null
    _display.value?.release()
    _display.value = null
    liveStream.clear()
    pool.changed(laneId,controller,false)
    if(pool.displays.value.isEmpty())PhoneLedger.restoreAll(context, services.shell.value)
    _state.value = PhoneTaskState(stepCount = _state.value.stepCount)
}

// ---------- manual takeover from the floating panel ----------

/** 「接管」: pauses the agent. False when there is no agent display or the agent's own handoff is pending. */
internal fun PhoneLane.beginManualTakeover(): Boolean {
    guide.value = null
    if (PhoneTakeover.of(context).pending.value != null) return false
    val d = _display.value ?: return false
    val app = runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull()
    if (!manual.begin(_state.value.sessionId ?: owner, app)) return false
    stopTicks.update { it + 1 }
    beforeManual = _state.value.status
    _state.update { it.copy(status = PhoneTaskState.Status.TakenOver, reason = "你在手动操作后台屏，AI 已暂停") }
    consent.audit("manual takeover begin pkg=${app ?: "?"}")
    return true
}

/** 「交还」: the waiting agent action continues and gets the returned sentence. */
internal fun PhoneLane.endManualTakeover(): String? {
    if (_state.value.status == PhoneTaskState.Status.WaitingForUser || PhoneTakeover.of(context).pending.value != null) return null
    val app = _display.value?.let { d -> runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull() }
    val note = manual.end(app) ?: return null
    // A running batch is invalidated by takeover. Never restore a stale "working" indicator.
    val back = beforeManual?.takeUnless { it == PhoneTaskState.Status.TakenOver || it == PhoneTaskState.Status.Working }
        ?: PhoneTaskState.Status.Idle
    beforeManual = null
    _state.update { if (it.status == PhoneTaskState.Status.TakenOver) it.copy(status = back, reason = null) else it }
    consent.audit("manual takeover end pkg=${app ?: "?"}")
    return note
}

/** One user input from the preview, injected into the agent display only while the user has taken over. */
internal suspend fun PhoneLane.manualInput(kind: ManualTakeover.Input, inject: suspend (IHoshinoPhoneShell, Int) -> Boolean): Boolean = withContext(Dispatchers.IO) {
    PhoneTakeover.of(context).userInput {
        if (manual.aiMayAct || inputInFlight || locked()) return@userInput false
        val shell = services.shell.value ?: return@userInput false
        val id = agentDisplayId()?.takeIf { it > 0 } ?: return@userInput false
        val ok = runCatching { inject(shell, id) }.getOrDefault(false)
        if (ok) manual.record(kind)
        ok
    }
}

internal fun PhoneLane.startWaitingForUser(sessionId: String, reason: String): Boolean {
    if (!manual.begin(sessionId, _state.value.app)) return false
    stopTicks.update { it + 1 }
    _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.WaitingForUser, reason = reason) }
    return true
}

internal fun PhoneLane.endWaitingForUser(sessionId: String) {
    val app = _display.value?.let { d -> runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull() }
    manual.end(app)
    _state.update {
        if (it.sessionId == sessionId && it.status == PhoneTaskState.Status.WaitingForUser) {
            it.copy(status = PhoneTaskState.Status.Working, reason = null)
        } else it
    }
}

/** Re-read the agent screen after the user handed it back (takeover). */
internal suspend fun PhoneLane.reread(sessionId: String): JSONObject? = screen?.let { s ->
    val snap = s.read()
    val prev = shown[sessionId]
    shown[sessionId] = snap
    screenJson(prev, snap).put("observation_id", snap.snapshotId)
}

internal fun PhoneLane.agentDisplayId(): Int? = _display.value?.displayId

/** The idle agent display is released after [IDLE_MS] so it costs nothing between tasks. */
internal fun PhoneLane.touchIdle() {
    idleJob?.cancel()
    idleJob = scope.launch { delay(IDLE_MS); lock.withLock { if (_state.value.status == PhoneTaskState.Status.Idle && viewers == 0 && !liveStream.active) release(null) } }
}

// ---------- m2.9.3: in-app virtual screen ----------

/** An in-app page / picture-in-picture shows the display: it is not released for idleness meanwhile. */
internal fun PhoneLane.retainViewer() { viewers++ }

/** The page / PiP went away (or to the background); an idle display is released after [IDLE_MS] as before. */
internal fun PhoneLane.releaseViewer() {
    viewers = (viewers - 1).coerceAtLeast(0)
    if (viewers == 0) touchIdle()
}

/**
 * 「启动虚拟屏」 without a task: creates the agent display (same guards as a task: Android 13+, accessibility on, helper
 * running). Returns null on success, else the reason to show. The display is empty until an app is opened on it.
 */
internal suspend fun PhoneLane.openViewer(): String? = try {
    val shell = requireReady()
    lock.withLock { screenFor(shell) }
    consent.audit("agent display opened from the in-app page")
    touchIdle()
    null
} catch (e: PhoneUnavailable) {
    e.message ?: "手机操作还没准备好"
} catch (t: Throwable) {
    "打不开虚拟屏：" + (t.message ?: t.javaClass.simpleName)
}

/** The user opens [pkg] on the display from the in-app page (a manual input: only while the user has taken over). */
internal suspend fun PhoneLane.userLaunch(pkg: String): Boolean {
    if (pkg == context.packageName) return false
    return manualInput(ManualTakeover.Input.Launch) { sh, id -> sh.startApp(id, pkg) == 0 }
}

/** Launcher apps for the in-app 「打开 App」 list (labels and packages only). */
internal fun PhoneLane.launcherApps(): List<PhoneApps.App> = PhoneApps.list(context)

/** In-app picture input (display pixels), injected only while the user has taken over (same seam as the floating panel). */
internal suspend fun PhoneLane.userTap(x: Int, y: Int): Boolean = manualInput(ManualTakeover.Input.Tap) { sh, id -> sh.injectTap(id, x, y) }

internal suspend fun PhoneLane.userLongPress(x: Int, y: Int, holdMs: Long): Boolean = manualInput(ManualTakeover.Input.LongPress) { sh, id ->
    sh.injectStroke(id, intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, holdMs.coerceIn(PreviewGeometry.LONG_PRESS_MS, PreviewGeometry.MAX_STROKE_MS)))
}

internal suspend fun PhoneLane.userSwipe(xs: IntArray, ys: IntArray, ts: LongArray): Boolean = manualInput(ManualTakeover.Input.Swipe) { sh, id -> sh.injectStroke(id, xs, ys, ts) }

/** Allowed navigation keys only (the helper refuses others: never power / volume / home). */
internal suspend fun PhoneLane.userKey(code: Int): Boolean = manualInput(ManualTakeover.Input.Key) { sh, id -> sh.injectKey(id, code) }

/**
 * Text from the in-app input box: printable text key by key, anything else (Chinese) through the helper's borrowed
 * clipboard + Ctrl+V, restored right after (the user's clipboard is never left changed). The text is never logged.
 */
internal suspend fun PhoneLane.userType(text: String): Boolean = typeAtDisplay(text) { true }

internal suspend fun PhoneLane.typeAtDisplay(text: String, valid: (Int) -> Boolean): Boolean = manualInput(ManualTakeover.Input.Text) { sh, id ->
    if (!valid(id)) return@manualInput false
    if (dev.hoshino.bridge.phone.shell.ShellText.typeable(text) && sh.injectText(id, text) == dev.hoshino.bridge.phone.shell.ShellText.TEXT_TYPED) true
    else if (text.length > dev.hoshino.bridge.phone.shell.ShellText.MAX_CHARS || sh.setClipText(text) != 1) false
    else try { valid(id) && sh.injectCtrlKey(id, android.view.KeyEvent.KEYCODE_V).also { delay(300) } } finally { runCatching { sh.restoreClip() } }
}
