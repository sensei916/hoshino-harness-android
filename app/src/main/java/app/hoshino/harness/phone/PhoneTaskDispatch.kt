package app.hoshino.harness.phone

import android.os.Build
import android.os.SystemClock
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun PhoneLane.handle(body: JSONObject, turn: Long? = null, active: () -> Boolean = { true }): JSONObject = try {
    val lane=body.optInt("lane",1)
    require(lane in 1..3)
    if(laneId==1 && lane>1 && !(body.optString("action")=="pool" && body.optString("operation")=="list")) {
        val child=pool.get(lane,session(body))
        try{child.handle(body,turn,active).put("lane",lane)}
        finally { if(child.display.value==null)pool.changed(lane,child,false) }
    }else when (val action = body.optString("action")) {
        "pool" -> controller.poolRequest(body)
        "live" -> controller.liveRequest(body)
        "macro_studio" -> withContext(Dispatchers.IO) {
            app.hoshino.harness.workbench.MacroStore.of(context).command(session(body),body)
        }
        "atlas" -> { session(body); atlas(body) }
        "hybrid" -> gated { hybrid(session(body), body, active) }
        "status" -> status()
        "diagnose" -> diagnose()
        "observe" -> gated { observe(session(body), body.optBoolean("full", false),body.optBoolean("tree_delta")) }
        "screenshot" -> gated {
            screenshot(
                session(body),
                body.optBoolean("marked", false),
                body.optInt("region_protocol", 0) == 1,
                body.optString("observation_id").takeIf { it.isNotBlank() },
                body.optBoolean("force", false),
            )
        }
        "steps", "find", "collect", "macro_run" -> {
            val sid = session(body)
            val id = body.optString("dispatch_id").ifBlank { java.util.UUID.randomUUID().toString() }
            val ticket = dispatches.begin(sid, id, manual)
            var retry = false
            try {
                gated(staleAfterWait = sid, ticket = ticket) {
                    when(action) {
                        "steps" -> steps(sid,body,ticket)
                        "macro_run" -> runLocalMacro(sid,body,ticket,active)
                        else -> read(sid,action,body,ticket)
                    }
                }.also { retry = it.optBoolean("retry") && body.has("dispatch_id") }
            } finally {
                if (retry) dispatches.pause(ticket) else dispatches.finish(ticket)
            }
        }
        // WP-4 (B-1): composite reads that loop on the phone and return one structured result.
        // find/collect scroll the agent display, so they wait behind a manual takeover like observe/steps.
        "query", "extract" -> gated { read(session(body), action, body) }
        "annotate" -> gated { annotate(session(body), body) }
        "grant" -> grant(session(body), body.getString("fingerprint"))
        "list_apps" -> listApps(body.optString("query"))
        // m2.9: lets the kernel's system_shell guard accept only commands that explicitly target the agent display.
        "display" -> JSONObject().put("ok", true).put("display", agentDisplayId() ?: JSONObject.NULL)
        "handoff" -> PhoneTakeover.of(context).request(session(body), body.optString("reason").take(300), controller)
        "drain" -> {
            // Retire this id even if the original HTTP request has not arrived. The input mutex
            // must be free before Node lets another writer past an unresponsive callback.
            dispatches.stop(session(body), "drain", body.getString("dispatch_id"))
            stopTicks.update { it + 1 }
            lock.withLock { JSONObject().put("drained", true) }
        }
        "stop" -> { stop(session(body), "stopped by request", body.optString("dispatch_id").ifBlank { null }); JSONObject().put("ok", true) }
        "release" -> gated { release(session(body)); JSONObject().put("ok", true) }
        else -> error("unknown phone action '$action'")
    }
} catch (e: PhoneUnavailable) {
    JSONObject().put("ok", false).put("error", e.message).put("code", e.code).put("setup", "设置 → 设置手机操作")
}

/**
 * Manual takeover gate: the agent's action waits while the user operates the display by hand. When it had to wait,
 * the hand-back sentence rides on the result (`user_takeover`). A step batch that waited is not run at all
 * ([staleAfterWait] = its session): its refs and plan were made for the screen before the user changed it.
 */
private suspend fun PhoneLane.gated(staleAfterWait: String? = null, ticket: PhoneDispatches.Ticket? = null, run: suspend () -> JSONObject): JSONObject {
    val w = manual.awaitAiAllowed(ManualTakeover.GATE_TIMEOUT_MS, ticket?.cancelled)
    ticket?.reason?.let { return JSONObject().put("ok", false).put("completed", false).put("reason", "stopped")
        .put("results", JSONArray()).put("stopped_at", 0) }
    if (!w.allowed) return JSONObject().put("ok", false).put("code", "user_takeover")
        .put("error", "user_takeover: the user is operating the agent display by hand; nothing was done. Wait, then phone_observe again.")
    if (staleAfterWait != null && (w.waited || ticket?.stopped(manual) != null)) {
        val out = JSONObject().put("ok", false).put("completed", false).put("results", JSONArray()).put("stopped_at", 0).put("reason", "user_takeover")
        manual.takeNote()?.let { out.put("user_takeover", it) }
        runCatching { reread(staleAfterWait) }.getOrNull()?.let { out.put("screen", it.optString("screen")).put("app", it.opt("app")) }
        return out
    }
    val out = run()
    manual.takeNote()?.let { out.put("user_takeover", it) }
    return out
}

internal fun PhoneLane.pointAt(d: AgentDisplay, x: Int, y: Int, teaching: Boolean, dispatch: Boolean = false) {
    if (!teaching && !consent.state.value.visibleControl) return
    val scene = GuideScene(d.displayId, d.generation, x.coerceIn(0, (d.width - 1).coerceAtLeast(0)), y.coerceIn(0, (d.height - 1).coerceAtLeast(0)), teaching, dispatch)
    guide.value = scene
    scope.launch { delay(if (teaching) 4000L else 1100L); guide.compareAndSet(scene, null) }
}

private fun PhoneLane.session(body: JSONObject): String = body.optString("sessionId").also { require(it.isNotBlank()) { "sessionId required" } }

// ---------- guards ----------

internal fun PhoneLane.requireReady(): IHoshinoPhoneShell {
    if (Build.VERSION.SDK_INT < PhoneServices.MIN_SDK) throw PhoneUnavailable("unsupported", "手机操作需要 Android 13 或更高版本（推荐 14+，后台屏有独立焦点）")
    PhoneAccessibilityService.instance.value ?: throw PhoneUnavailable("accessibility", "Hoshino 的无障碍服务没有开启")
    return services.shell.value ?: run {
        scope.launch { services.ensure() }
        throw PhoneUnavailable("helper", "外部 Shizuku 服务未运行或未授权，请在系统中手动检查。Hoshino 不会自动启用无线调试。")
    }
}

// Screen-off alone does not stop a user-started virtual display. Never dismiss the system keyguard.
internal fun PhoneLane.locked(): Boolean = device.locked.value && (_display.value == null ||
    context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)

/**
 * m2.10 lock gate for actions that change the agent display. Waits (outside the action mutex) while the phone is
 * locked or dark, showing 「等待解锁」; continues by itself after unlock. Returns null to go on, or the answer to give
 * the kernel instead: `waiting_unlock` + retry (this call's budget ran out; the plugin calls again), or throws
 * `locked` after [LockGate.TIMEOUT_MS] in total.
 */
internal suspend fun PhoneLane.awaitUnlock(sessionId: String, callStart: Long, ticket: PhoneDispatches.Ticket): JSONObject? {
    if(!locked())return null
    val before = _state.value
    val outcome = unlockGate.await(sessionId, callStart, { ticket.stopped(manual) }, stopTicks, onWaiting = { waiting ->
        if (waiting) {
            consent.audit("phone locked: task waits for unlock")
            _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.WaitingUnlock, reason = LockGate.WAITING_TEXT) }
        }
    })
    return when (outcome) {
        is LockGate.Outcome.Clear -> {
            if (outcome.waitedMs > 0) {
                consent.audit("phone unlocked after ${outcome.waitedMs} ms: task continues")
                _state.update { if (it.status == PhoneTaskState.Status.WaitingUnlock) it.copy(status = before.status.takeIf { s -> s != PhoneTaskState.Status.WaitingUnlock } ?: PhoneTaskState.Status.Idle, reason = null) else it }
            }
            null
        }
        is LockGate.Outcome.StillWaiting -> JSONObject().put("ok", false).put("code", "waiting_unlock").put("retry", true)
            .put("waited_ms", outcome.waitedMs).put("left_ms", outcome.leftMs)
            .put("error", "waiting_unlock: the phone is locked; nothing was done yet, still waiting for the user to unlock")
        is LockGate.Outcome.TimedOut -> {
            consent.audit("phone stayed locked ${outcome.waitedMs} ms: task fails with locked")
            _state.update { if (it.status == PhoneTaskState.Status.WaitingUnlock) it.copy(status = PhoneTaskState.Status.Idle, reason = LockGate.TIMED_OUT_TEXT) else it }
            throw PhoneUnavailable("locked", "locked: the phone stayed locked or dark for ${outcome.waitedMs / 60_000} min; nothing was done. ${LockGate.TIMED_OUT_TEXT}")
        }
        is LockGate.Outcome.Stopped -> {
            _state.update { if (it.status == PhoneTaskState.Status.WaitingUnlock) it.copy(status = PhoneTaskState.Status.Idle, reason = outcome.why) else it }
            JSONObject().put("ok", false).put("code", "stopped").put("completed", false).put("results", JSONArray()).put("stopped_at", 0)
                .put("reason", "stopped").put("error", "stopped: ${outcome.why}; nothing was done")
        }
    }
}

internal fun PhoneLane.claim(sessionId: String) {
    // 286: do not block other sessions/subagents with single-owner busy errors; [lock] serializes access safely.
    owner = sessionId
}

internal suspend fun PhoneLane.screenFor(shell: IHoshinoPhoneShell): AndroidPhoneScreen {
    screen?.let { s -> if (_display.value != null) return s }
    val createStart = SystemClock.elapsedRealtime()
    val d = withContext(Dispatchers.Main) { AgentDisplay.create(context, shell) }
    telemetry.recordDisplayCreate(SystemClock.elapsedRealtime() - createStart)
    _display.value = d
    pool.changed(laneId,controller,true)
    val s = AndroidPhoneScreen(context, d.displayId, { services.shell.value }, d, { ocr }, yieldOnSharedApp = false)
    screen = s
    return s
}
