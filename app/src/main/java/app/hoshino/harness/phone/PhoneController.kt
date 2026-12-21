package app.hoshino.harness.phone

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import app.hoshino.harness.phone.ocr.OcrModels
import app.hoshino.harness.phone.ocr.PhoneOcr
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import app.hoshino.harness.phone.PhoneTrace.Phase
import java.util.concurrent.ConcurrentHashMap

/** What the capsule, the chat picture-in-picture and notifications show about the running phone task. */
data class PhoneTaskState(
    val sessionId: String? = null,
    val status: Status = Status.Idle,
    val app: String? = null,
    /** The last three steps, with separate summaries for users and developers. */
    val recent: List<String> = emptyList(),
    /** Why the user is needed / why it stopped. */
    val reason: String? = null,
    /** m2.12: phone steps executed in this process (monotonic); the ball shows the delta since its task began. */
    val stepCount: Int = 0,
    val recentDebug: List<String> = emptyList(),
) {
    enum class Status { Idle, Working, NeedsUser, Approval, WaitingForUser, TakenOver,
        /** m2.10: the phone is locked or dark; the action waits and continues by itself after unlock ([LockGate]). */
        WaitingUnlock }

    fun stepsForDisplay(debug: Boolean): List<String> = if (debug) recentDebug else recent
}

/**
 * The single execution entry for phone actions (RT13). Every tool call from the `android-phone` plugin
 * arrives here through the `phone` bridge callback and goes: guards (setup ready, screen not locked, one task
 * at a time, never Hoshino itself unless allowed — AP7) → [StepRunner] (irreversible check: stops with a
 * pending approval unless the exact step on the exact screen was granted once) → execute → verify by code
 * (expectations, [ActionEffects], [ScreenDiff]) → record (local audit, no content). Approval itself is decided in
 * the kernel by the existing hoshino-m2 approval policy; this class only consumes one-shot grants.
 */
class PhoneController private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Application context (m2.9.3: for the in-app virtual screen helpers). */
    val appContext: Context get() = context
    private val services get() = PhoneServices.of(context)
    private val consent get() = PhoneConsent.of(context)
    private val lock = Mutex()
    private val _state = MutableStateFlow(PhoneTaskState())
    val state: StateFlow<PhoneTaskState> = _state.asStateFlow()
    private val _display = MutableStateFlow<AgentDisplay?>(null)
    /** The agent display while it exists (frames for the capsule / picture-in-picture). */
    val display: StateFlow<AgentDisplay?> = _display.asStateFlow()
    private var screen: AndroidPhoneScreen? = null
    private var owner: String? = null
    private val shown = ConcurrentHashMap<String, ScreenSnapshot>()
    private var screenMisses = 0
    private val grants = ConcurrentHashMap<String, Long>()
    private val stops = ConcurrentHashMap<String, String>()
    private var idleJob: Job? = null
    /** A-7: recent step timings (numbers and step kinds only) for `phone_status` and the benchmark. */
    val telemetry = StepTelemetry()
    val ocr: PhoneOcr? get() = OcrModels.engine(context)
    /** Floating-panel takeover: while active every agent action waits (AI paused) and only the user's input goes in. */
    val manual = ManualTakeover()
    private var beforeManual: PhoneTaskState.Status? = null
    private val shapePrefs = context.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
    var debugSteps: Boolean
        get() = shapePrefs.getBoolean("debug-steps", false)
        set(enabled) { shapePrefs.edit().putBoolean("debug-steps", enabled).apply() }
    private val _orientationMode = MutableStateFlow(OrientationMode.of(shapePrefs.getString("orientation", null)))
    /** m2.9.2: 竖屏 / 横屏 / 跟随 App for the agent display (panel control, persisted). */
    val orientationMode: StateFlow<OrientationMode> = _orientationMode.asStateFlow()
    private val frameSizes = setOf(50, 75, 100)
    private val _resolution = MutableStateFlow(shapePrefs.getInt("resolution-percent", 100).takeIf { it in frameSizes } ?: 100)
    val resolution = _resolution.asStateFlow()
    private val follower = OrientationFollower()
    private var followJob: Job? = null
    /** m2.9.3: in-app virtual screen pages / picture-in-picture currently showing the display (keeps it from idling out). */
    @Volatile private var viewers = 0
    private val _taskSince = MutableStateFlow<Long?>(null)
    /** m2.9.3: when the current phone task became active (elapsed time in the in-app page), null while idle. */
    val taskSince: StateFlow<Long?> = _taskSince.asStateFlow()
    /** m2.10: screen on/off + keyguard, shared with the capsule. */
    val device: DeviceState = DeviceState.of(context)
    private val stopTicks = MutableStateFlow(0L)
    private val unlockGate = LockGate(device.locked, { SystemClock.elapsedRealtime() })
    private val awake = KeepAwake(ScreenDimWakeLock(context), scope)

    init {
        scope.launch {
            _state.map { it.status != PhoneTaskState.Status.Idle }.distinctUntilChanged().collect { active ->
                _taskSince.value = if (active) _taskSince.value ?: SystemClock.elapsedRealtime() else null
            }
        }
        // m2.9: a foreground service (with its ongoing notice) lives exactly as long as the agent display.
        scope.launch {
            _display.map { it != null }.distinctUntilChanged().collect { exists ->
                PhoneTaskForeground.sync(context, exists)?.let { consent.audit("phone task foreground service not started: ${it.javaClass.simpleName}") }
            }
        }
        // m2.10 「任务期间保持亮屏并调暗」: hold a dim screen lock while the task works, release when it ends.
        scope.launch {
            val sessions = runCatching { app.hoshino.harness.core.Hoshino.client.sessions }.getOrNull()
                ?: MutableStateFlow(emptyList<app.hoshino.harness.core.SessionInfo>())
            combine(PhoneKeepAwakeSetting.of(context).on, _display, _state, sessions) { on, d, s, list ->
                KeepAwake.demand(on, d != null, s.status, s.sessionId != null && list.any { it.id == s.sessionId && it.running })
            }.distinctUntilChanged().collect { awake.on(it) }
        }
        // User frame-rate setting (5–60 fps) follows the display as it is created and recreated.
        scope.launch { combine(_display, PhoneDisplayFps.of(context).fps) { d, fps -> d to fps }.collect { (d, fps) -> d?.userFps = fps } }
        // m2.9.2: a new display starts in the picked orientation; Follow-App watches the app in front while it exists.
        scope.launch {
            combine(_display, _orientationMode, _resolution) { d, m, size -> Triple(d, m, size) }.collect { (d, m, _) ->
                followJob?.cancel(); followJob = null; follower.reset()
                if (d == null) return@collect
                lock.withLock {
                    if (_display.value !== d) return@withLock
                    when (m) {
                        OrientationMode.Portrait -> applyOrientation(d, DisplayOrientation.Portrait)
                        OrientationMode.Landscape -> applyOrientation(d, DisplayOrientation.Landscape)
                        OrientationMode.FollowApp -> applyOrientation(d, d.orientation)
                    }
                }
                if (m == OrientationMode.FollowApp) {
                    followJob = scope.launch { while (true) { delay(FOLLOW_MS); followApp(d) } }
                }
            }
        }
    }

    /** Panel pick. Fixed orientations apply at once; Follow-App applies from the next observation. */
    fun setOrientationMode(mode: OrientationMode) {
        shapePrefs.edit().putString("orientation", mode.key).apply()
        _orientationMode.value = mode
    }

    fun setResolution(percent: Int) {
        if (percent !in frameSizes) return
        shapePrefs.edit().putInt("resolution-percent", percent).apply()
        _resolution.value = percent
    }

    private fun applyOrientation(d: AgentDisplay, o: DisplayOrientation): Boolean {
        val scale = _resolution.value / 100f
        val (w, h) = OrientationPolicy.sizeFor(o, (d.shortSide * scale).toInt(), (d.longSide * scale).toInt())
        if (w == d.width && h == d.height) return true
        val ok = d.resize(w, h)
        consent.audit("agent display ${o.key} ${w}x$h ok=$ok")
        if (!ok) _state.update { it.copy(reason = "后台屏横竖切换需要新版手机助手：到 设置 → 设置手机操作 重新连接助手后再试") }
        return ok
    }

    private suspend fun followApp(d: AgentDisplay) {
        if (_display.value !== d) return
        val shell = services.shell.value ?: return
        val pkg = runCatching { shell.topPackage(d.displayId) }.getOrNull()
        val cls = runCatching { shell.topActivity(d.displayId) }.getOrNull()
        val manifest = if (pkg != null && cls != null) runCatching {
            @Suppress("DEPRECATION") context.packageManager.getActivityInfo(android.content.ComponentName(pkg, if (cls.startsWith(".")) pkg + cls else cls), 0).screenOrientation
        }.getOrNull() else null
        val window = appWindowSize(d.displayId)?.let { (w, h) -> OrientationPolicy.fromWindow(w, h, d.width, d.height) }
        val target = OrientationPolicy.target(OrientationMode.FollowApp, d.orientation, OrientationPolicy.fromManifest(manifest), window)
        val change = follower.observe(d.orientation, target) ?: return
        // Never reshape the display under a running step: try again on the next observation.
        if (!lock.tryLock()) return
        try { applyOrientation(d, change) } finally { lock.unlock() }
    }

    /** Bounds of the largest application window on [displayId] (accessibility windows), or null. */
    private fun appWindowSize(displayId: Int): Pair<Int, Int>? {
        val svc = PhoneAccessibilityService.instance.value ?: return null
        return runCatching {
            svc.windowsOn(displayId).filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .map { android.graphics.Rect().also(it::getBoundsInScreen) }
                .maxByOrNull { it.width().toLong() * it.height() }?.let { it.width() to it.height() }
        }.getOrNull()
    }

    internal val control = ControlArbiter(SystemClock::elapsedRealtime)
    internal val trace = PhoneTrace(SystemClock::elapsedRealtimeNanos)
    internal val guide = MutableStateFlow<GuideScene?>(null)
    private val lane = Mutex()
    private val previewPresence = PreviewPresence()
    private var lastImage: Pair<ControlArbiter.Lease, VisualDelta>? = null
    private var evidence: Pair<ControlArbiter.Lease, ScreenSnapshot>? = null
    init {
        scope.launch { device.locked.collect { if (it) interruptPreview() } }
    }
    private var pendingGrant: Pair<ControlArbiter.Lease, String>? = null

    internal fun startTurn(sid: String, number: Long) {
        control.start(ControlArbiter.Turn(sid, number))
        stops.remove(sid)
        grants.clear()
    }
    internal fun endTurn(sid: String) { control.close(sid); guide.value = null }
    internal fun localTiming(): String = JSONObject().put("schema","hoshino-phone-realtime/1")
        .put("clock","elapsedRealtimeNanos").put("marks",JSONArray(trace.snapshot().map {
            JSONArray(listOf(it.batch,it.phase.name,it.ns))
        })).toString()
    internal fun mountPreview(token: Any, display: AgentDisplay, generation: Long) {
        previewPresence.mount(token, display, generation)
    }
    internal fun previewFrame(token: Any, display: AgentDisplay, generation: Long, ready: Boolean) {
        if (previewPresence.frame(token, ready) && _display.value === display && display.generation == generation) interruptPreview()
    }
    internal fun unmountPreview(token: Any, display: AgentDisplay, generation: Long) {
        if (previewPresence.unmount(token) && _display.value === display && display.generation == generation) interruptPreview()
    }
    private fun previewState(d: AgentDisplay) = previewPresence.state(d, d.generation)
    private fun requireVisiblePreview(d: AgentDisplay) = when (previewState(d)) {
        PreviewPresence.State.READY -> Unit
        PreviewPresence.State.WAITING_FRAME -> throw PhoneUnavailable("preview_waiting_frame",
            "虚拟屏预览已打开，正在等第一帧。画面显示后再尝试；如果未显示，请在虚拟屏页面检查画面。")
        PreviewPresence.State.NOT_VISIBLE -> throw PhoneUnavailable("preview_not_visible",
            "虚拟屏在运行，但没有可见预览。请打开全屏虚拟屏预览，或在虚拟屏页点「显示小窗」后回到聊天。")
    }
    internal fun interruptPreview() {
        control.close()
        grants.clear()
        guide.value = null
        trace.mark(Phase.STOP)
    }

    private fun blocked(): Nothing = throw PhoneUnavailable("reobserve",
        "已停止。请在「设置手机操作」中允许可见虚拟屏请求，在当前对话打开虚拟屏，手动选择一个应用，保持预览可见并确认。页面变化后请重新发起任务。")

    suspend fun handle(body: JSONObject, turn: Long? = null, active: () -> Boolean = { false }): JSONObject = try {
        when (val action = body.optString("action")) {
            "status" -> status()
            "diagnose" -> diagnose()
            "list_apps" -> listApps(body.optString("query"))
            "stop" -> { stop(session(body), "stopped by request"); JSONObject().put("ok", true) }
            "display" -> JSONObject().put("ok", false).put("display", JSONObject.NULL)
            "release" -> {
                if (!active()) blocked()
                lock.withLock { release(session(body)) }
                JSONObject().put("ok", true)
            }
            "handoff" -> {
                if (!active() || _display.value?.let(::previewState) != PreviewPresence.State.READY) blocked()
                interruptPreview()
                PhoneTakeover.of(context).request(session(body), body.optString("reason").take(300), this)
            }
            "observe", "screenshot", "query", "extract", "steps", "grant", "annotate" -> {
                if (!active() || turn == null || locked() || !lane.tryLock()) blocked()
                try {
                    lock.withLock { visibleCall(ControlArbiter.Turn(session(body), turn), action, body, active) }
                } finally { lane.unlock() }
            }
            else -> blocked()
        }
    } catch (e: PhoneUnavailable) {
        JSONObject().put("ok", false).put("error", e.message).put("code", e.code)
    }

    private inner class Session(
        val lease: ControlArbiter.Lease, val d: AgentDisplay, val s: AndroidPhoneScreen,
        val window: Int, val active: () -> Boolean
    ) {
        val sid = lease.turn.session
        private val service = PhoneAccessibilityService.instance.value
        private val helper = services.shell.value
        fun check() {
            if (!control.valid(lease) || !consent.state.value.confirmed || !consent.state.value.visibleControl ||
                !active() || device.refresh() || locked() || !manual.aiMayAct ||
                previewState(d) != PreviewPresence.State.READY || _display.value !== d || screen !== s || d.generation != lease.generation ||
                helper == null || helper !== lease.helper || service !== lease.service || services.shell.value !== helper || service == null ||
                service !== PhoneAccessibilityService.instance.value || !d.permitsCapture()) blocked()
            val w = service.windowsOn(d.displayId).singleOrNull() ?: blocked()
            if (service.foreground.value == lease.pkg || w.id != window || w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ||
                w.root?.packageName?.toString() != lease.pkg) blocked()
        }
        suspend fun fresh(): ScreenSnapshot {
            check()
            val snap = s.read()
            check()
            if (!PlanGuard.safe(snap, lease.pkg)) blocked()
            trace.mark(Phase.TREE)
            return snap
        }
        suspend fun review(summary: String, before: ScreenSnapshot, write: Boolean) {
            if (!control.ask(lease, summary, write)) blocked()
            if (!PlanGuard.same(before, fresh())) blocked()
            trace.mark(Phase.APPROVED)
        }
    }

    private suspend fun visibleCall(t: ControlArbiter.Turn, action: String, body: JSONObject, active: () -> Boolean): JSONObject {
        trace.mark(Phase.START)
        val d = _display.value ?: blocked()
        requireVisiblePreview(d)
        val s = screen ?: blocked()
        val sid = t.session
        val service = PhoneAccessibilityService.instance.value ?: blocked()
        val win = service.windowsOn(d.displayId).singleOrNull() ?: blocked()
        val pkg = win.root?.packageName?.toString() ?: blocked()
        if (pkg == context.packageName || !active() || !consent.state.value.confirmed || !consent.state.value.visibleControl ||
            pkg in setOf("android","com.android.systemui","com.android.permissioncontroller","com.google.android.permissioncontroller")) blocked()
        val l = control.open(t, d.displayId, d.generation, pkg, win.id, service, services.shell.value)
            ?: run { control.close(sid); blocked() }
        val session = Session(l, d, s, win.id, active)
        try {
            claim(sid)
            touchIdle()
            _state.update { it.copy(sessionId = sid, app = pkg) }
            if (locked()) blocked()
            if (action == "steps" && awaitUnlock(sid,SystemClock.elapsedRealtime()) != null) blocked()
            val before = session.fresh()
            val previous = evidence?.takeIf { it.first === l }?.second
            val supplied = body.optString("observation_id")
            val matches = previous != null && PlanGuard.same(previous,before) &&
                (supplied.isEmpty() || supplied == previous.snapshotId)
            val result = when (action) {
                "observe", "query", "extract" -> {
                    if (previous == null) session.review("允许本轮读取当前应用的界面文字并交给已选模型，最多 60 秒。操作和图片须另行确认。", before, false)
                    evidence = l to before
                    shown[sid] = before
                    val out = screenJson(previous.takeUnless { body.optBoolean("full") }, before)
                    if (action == "query") {
                        val (items,total) = ScreenQueries.query(before, ElementQuery.parse(body))
                        out.put("total",total).put("screen", ScreenQueries.renderMatches(items))
                    } else if (action == "extract") {
                        val params = ExtractParams.parse(body)
                        out.put("mode",params.mode.name).put("screen",ScreenQueries.extract(before,params))
                    }
                    attachAppNotes(sid,pkg,out)
                    out.put("observation_id",before.snapshotId)
                }
                "screenshot" -> {
                    val marked = body.optBoolean("marked")
                    if (marked && (!matches || supplied.isBlank() || body.optInt("region_protocol") != 1)) blocked()
                    session.review("将本次虚拟屏变化区域或完整截图发送给已选模型，仅此一次。", before, false)
                    val image = screenshot(session, before, marked)
                    if (!PlanGuard.same(before, session.fresh())) blocked()
                    image
                }
                "annotate" -> {
                    if (!matches || supplied.isBlank()) blocked()
                    val ref = body.optString("ref")
                    val node = before.byRef(ref) ?: blocked()
                    pointAt(d,node,true)
                    JSONObject().put("ok",true)
                }
                "grant" -> {
                    val fp = body.getString("fingerprint")
                    if (!matches || pendingGrant != (l to fp)) blocked()
                    pendingGrant = null
                    grant(sid,fp)
                }
                else -> {
                    val steps = PhoneStep.parseAll(body.getJSONArray("steps"))
                    if (!matches || !PlanGuard.legal(steps,pkg)) blocked()
                    val target = PlanGuard.exact(steps.first(),before) ?: blocked()
                    val risk = IrreversibleDetector.classify(steps.first(),before,target)
                    if (risk?.action == IrrevAction.pay || (risk != null && steps.size > 1)) blocked()
                    val summary = steps.mapIndexed { index, step ->
                        val label = if (index == 0) target.name else step.target.orEmpty()
                        if (label.length > 100 || label.any { it.isISOControl() || Character.getType(it) == 16 }) blocked()
                        val draft = step.text.orEmpty()
                        if (draft.length > 200 || draft.any { it.isISOControl() || Character.getType(it) == 16 }) blocked()
                        val detail = when (step.kind) {
                            StepKind.type -> "填入「$draft」"
                            StepKind.clear -> "清空"
                            StepKind.scroll -> if (step.direction == "down") "向下滚动" else "向上滚动"
                            else -> "点击"
                        }
                        "${index+1}. $detail「$label」"
                    }.joinToString("\n")
                    pointAt(d,target,false)
                    session.review(summary, before, true)
                    runSteps(session, body, steps, before)
                }
            }
            session.check()
            trace.mark(Phase.RESULT)
            return result
        } catch (e: Exception) {
            control.close(sid)
            guide.value = null
            throw e
        }
    }

    private fun pointAt(d: AgentDisplay, t: UiElement, teaching: Boolean, dispatch: Boolean = false) {
        val scene = GuideScene(d.displayId, d.generation, t.px, t.py, teaching,dispatch)
        guide.value = scene
        scope.launch { delay(if (teaching) 4000L else 1100L); guide.compareAndSet(scene,null) }
    }

    private fun session(body: JSONObject): String = body.optString("sessionId").also { require(it.isNotBlank()) { "sessionId required" } }

    // ---------- guards ----------

    private fun requireReady(): IHoshinoPhoneShell {
        if (Build.VERSION.SDK_INT < PhoneServices.MIN_SDK) throw PhoneUnavailable("unsupported", "手机操作需要 Android 13 或更高版本（推荐 14+，后台屏有独立焦点）")
        PhoneAccessibilityService.instance.value ?: throw PhoneUnavailable("accessibility", "Hoshino 的无障碍服务没有开启")
        return services.shell.value ?: run {
            scope.launch { services.ensure() }
            throw PhoneUnavailable("helper", "外部 Shizuku 服务未运行或未授权，请在系统中手动检查。Hoshino 不会自动启用无线调试。")
        }
    }

    private fun locked(): Boolean = device.locked.value

    /**
     * m2.10 lock gate for actions that change the agent display. Waits (outside the action mutex) while the phone is
     * locked or dark, showing 「等待解锁」; continues by itself after unlock. Returns null to go on, or the answer to give
     * the kernel instead: `waiting_unlock` + retry (this call's budget ran out; the plugin calls again), or throws
     * `locked` after [LockGate.TIMEOUT_MS] in total.
     */
    private suspend fun awaitUnlock(sessionId: String, callStart: Long): JSONObject? {
        val before = _state.value
        val outcome = unlockGate.await(sessionId, callStart, { stops[sessionId] }, stopTicks, onWaiting = { waiting ->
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

    private suspend fun claim(sessionId: String) {
        val current = owner
        if (current != null && current != sessionId && _state.value.status != PhoneTaskState.Status.Idle) throw PhoneUnavailable("busy", "另一个会话正在使用手机，先等它完成或在胶囊里停止")
        owner = sessionId
    }

    private suspend fun screenFor(shell: IHoshinoPhoneShell): AndroidPhoneScreen {
        screen?.let { s -> if (_display.value != null) return s }
        val createStart = SystemClock.elapsedRealtime()
        val d = withContext(Dispatchers.Main) { AgentDisplay.create(context, shell) }
        telemetry.recordDisplayCreate(SystemClock.elapsedRealtime() - createStart)
        _display.value = d
        val s = AndroidPhoneScreen(context, d.displayId, { services.shell.value }, d, { ocr })
        screen = s
        return s
    }

    private inner class GuardedPort(
        val session: Session, val steps: List<PhoneStep>, val before: ScreenSnapshot
    ) : PhonePort by session.s {
        private var index = 0
        override val exactExpect = true
        override suspend fun read(): ScreenSnapshot = session.fresh()
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
            val s = session.s
            val old = s.last ?: blocked()
            val current = session.fresh()
            val pkg = session.lease.pkg
            if (steps.getOrNull(index) != step || !PlanGuard.same(old,current) ||
                (index == 0 && !PlanGuard.same(before,current)) ||
                target == null || PlanGuard.exact(step,current) != target) blocked()
            val risk = IrreversibleDetector.classify(step,current,target)
            if (risk?.action == IrrevAction.pay || (risk != null && steps.size > 1)) blocked()
            if (index < steps.lastIndex && current.texts.any { it == step.expect?.text }) blocked()
            val ok = s.dispatchNode(step,target,pkg,session.window) { input ->
                session.check()
                control.dispatch(session.lease) {
                    trace.mark(Phase.DISPATCH)
                    try { input().also { if (it) trace.mark(Phase.ACCEPTED) } }
                    finally { trace.mark(Phase.DRAINED) }
                }
            }
            index++
            session.check()
            if (ok) pointAt(session.d,target,false,dispatch=true)
            _state.update { it.copy(recent = (it.recent + step.userSummary()).takeLast(3), stepCount = it.stepCount + 1) }
            return ActionOutcome(ok, if (ok) null else "node rejected")
        }
    }

    /** m2.21：会话第一次进入某 App 时，把 App 知识库里该 App 的经验直接附在结果里（省一次 phone_app_note_get 往返）。 */
    private val appNotes = AppNotesInjector()
    private fun attachAppNotes(sessionId: String, pkg: String?, out: JSONObject) {
        if (pkg == null || pkg == context.packageName) return
        appNotes.pick(sessionId, pkg) { AppKnowledge.forPackage(context, it) }?.let { (app, notes) -> out.put("app_notes", AppNotesInjector.json(app, notes)) }
    }

    private fun screenJson(prev: ScreenSnapshot?, snap: ScreenSnapshot): JSONObject = JSONObject()
        .put("ok", true)
        .put("app", snap.packageName ?: JSONObject.NULL)
        .put("screen", ScreenDiff.render(prev, snap))
        .put("secure", snap.secure)
        .put("ocr", snap.ocrUsed)
        .put("actionable_nodes", snap.elements.count { it.clickable || it.editable }).put("unchanged_actions", screenMisses)
        .apply {
            SystemScreens.chooser(snap)?.let { c -> put("chooser", JSONObject().put("title", c.title).put("options", JSONArray(c.options.map { o -> JSONObject().put("ref", o.ref).put("label", o.label).put("clone", o.clone ?: JSONObject.NULL) }))) }
            SystemScreens.needsUser(snap)?.let { n -> put("needs_user", JSONObject().put("reason", n.reason)) }
            if (snap.secure) put("hint", "secure screen (FLAG_SECURE or black frame): no picture/text; use phone_handoff so the user handles it")
        }

    private suspend fun screenshot(session: Session, reference: ScreenSnapshot, marked: Boolean): JSONObject {
        val stamp = session.d.latestStamp() ?: blocked()
        val frame = session.s.frame() ?: blocked()
        try {
            if (frame.width != reference.width || frame.height != reference.height ||
                stamp != session.d.latestStamp() || FrameMath.isBlack(frame.width,frame.height,frame::getPixel)) blocked()
            val delta = if (marked) VisualDelta.sample(frame.width,frame.height,frame::getPixel) else null
            val region = delta?.crop(lastImage?.takeIf { it.first === session.lease }?.second, reference.elements)
            if (delta != null) lastImage = session.lease to delta
            val rect = region ?: PxRect(0,0,frame.width,frame.height)
            val selection = if (region != null) Bitmap.createBitmap(frame,rect.x,rect.y,rect.w,rect.h) else frame
            try {
                val (w,h) = ShotScale.target(rect.w,rect.h)
                val scaled = Bitmap.createScaledBitmap(selection,w,h,true)
                try {
                    val image = if (marked && region == null) ScreenMarkers.draw(scaled,reference) else scaled
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        check(image.compress(Bitmap.CompressFormat.JPEG,ShotScale.QUALITY,out))
                        return app.hoshino.harness.core.AppMedia(context).jpegBlock(out.toByteArray(),"phone-screen.jpg")
                            .put("visual_evidence",JSONObject().put("kind",if (region == null) "full" else "crop")
                                .put("frame_seq",stamp.seq).put("source_w",frame.width).put("source_h",frame.height)
                                .put("rect_px",JSONArray(listOf(rect.x,rect.y,rect.x+rect.w,rect.y+rect.h)))
                                .put("encoded_w",w).put("encoded_h",h))
                    } finally { if (image !== scaled) image.recycle() }
                } finally { if (scaled !== selection) scaled.recycle() }
            } finally { if (selection !== frame) selection.recycle() }
        } finally { frame.recycle() }
    }

    private suspend fun runSteps(session: Session, body: JSONObject, steps: List<PhoneStep>, initial: ScreenSnapshot): JSONObject {
        val sessionId = session.sid
        val l = session.lease
        val start = SystemClock.elapsedRealtime()
        _state.update { it.copy(status = PhoneTaskState.Status.Working, reason = null) }
        try {
            val runner = StepRunner(GuardedPort(session,steps,initial), { consumeGrant(sessionId,it) },
                stopRequested = { if (!control.valid(l)) "stopped" else null })
            val r = runner.run(steps, body.optString("app_label").ifBlank { null })
            for (x in r.results) x.timing?.let { telemetry.record(steps[x.index].kind.name,x.ok,it) }
            val after = r.screen ?: blocked()
            if (!PlanGuard.safe(after,l.pkg) || !PlanGuard.same(after,session.fresh())) blocked()
            val out = screenJson(initial,after).put("ok",r.completed).put("completed",r.completed)
                .put("results",JSONArray(r.results.map { x -> JSONObject().put("index",x.index).put("ok",x.ok)
                    .put("step",steps[x.index].kind.name).put("waited_ms",x.waitedMs).put("met",x.met ?: JSONObject.NULL)
                    .apply { x.timing?.let { put("ms",it.json()) } } }))
                .put("total_ms",SystemClock.elapsedRealtime()-start)
                .put("observation_id",after.snapshotId)
            r.stoppedAt?.let { out.put("stopped_at",it).put("reason",r.reason) }
            r.pending?.let {
                if (steps.size != 1) blocked()
                pendingGrant = l to it.fingerprint
                out.put("pending",JSONObject().put("index",it.index).put("step",it.step).put("action",it.action.name)
                    .put("matched",it.matched).put("fingerprint",it.fingerprint).put("app",it.packageName))
            }
            evidence = if (r.completed || r.pending != null) l to after else null
            shown[sessionId] = after
            val effect = ActionEffects.of(initial,after,r.frameChanged)
            return out.put("effect",effect.effect.name).put("tree_blind",effect.treeBlind)
        } finally {
            _state.update { if (it.status == PhoneTaskState.Status.Working) it.copy(status = PhoneTaskState.Status.Idle) else it }
        }
    }

    /** Called by the plugin after the kernel's approval policy approved one pending irreversible step. */
    private fun grant(sessionId: String, fingerprint: String): JSONObject {
        require(fingerprint.matches(Regex("[0-9a-f]{32}"))) { "bad fingerprint" }
        grants["$sessionId:$fingerprint"] = SystemClock.elapsedRealtime() + GRANT_MS
        _state.update { if (it.status == PhoneTaskState.Status.Approval) it.copy(status = PhoneTaskState.Status.Working, reason = null) else it }
        return JSONObject().put("ok", true).put("expires_in_ms", GRANT_MS)
    }

    /** One-shot: the grant is removed whether or not it is still valid. */
    private fun consumeGrant(sessionId: String, fp: String): Boolean {
        val until = grants.remove("$sessionId:$fp") ?: return false
        return SystemClock.elapsedRealtime() <= until
    }

    private fun listApps(query: String): JSONObject {
        val apps = PhoneApps.list(context).filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }.take(300)
        return JSONObject().put("ok", true).put("apps", JSONArray(apps.map { JSONObject().put("label", it.label).put("package", it.packageName) }))
    }

    fun stop(sessionId: String?, why: String) {
        control.close(sessionId)
        trace.mark(Phase.STOP)
        guide.value = null
        grants.clear()
        val sid = sessionId ?: owner ?: return
        stops[sid] = why
        stopTicks.update { it + 1 }
        _state.update { if (it.sessionId == sid) it.copy(status = PhoneTaskState.Status.Idle, reason = why) else it }
        PhoneTakeover.of(context).stop(sid)
    }

    fun release(sessionId: String?) {
        if (sessionId != null && owner != null && owner != sessionId) return
        interruptPreview()
        evidence = null
        lastImage = null
        owner = null
        sessionId?.let(unlockGate::forget)
        sessionId?.let(appNotes::forget)
        shown.clear()
        grants.clear()
        screen = null
        _display.value?.release()
        _display.value = null
        PhoneLedger.restoreAll(context, services.shell.value)
        _state.value = PhoneTaskState(stepCount = _state.value.stepCount)
    }

    // ---------- manual takeover from the floating panel ----------

    /** 「接管」: pauses the agent. False when there is no agent display or the agent's own handoff is pending. */
    fun beginManualTakeover(): Boolean {
        interruptPreview()
        if (PhoneTakeover.of(context).pending.value != null) return false
        val d = _display.value ?: return false
        val app = runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull()
        if (!manual.begin(_state.value.sessionId ?: owner, app)) return false
        beforeManual = _state.value.status
        _state.update { it.copy(status = PhoneTaskState.Status.TakenOver, reason = "你在手动操作后台屏，AI 已暂停") }
        consent.audit("manual takeover begin pkg=${app ?: "?"}")
        return true
    }

    /** 「交还」: the waiting agent action continues and gets the returned sentence. */
    fun endManualTakeover(): String? {
        if (_state.value.status == PhoneTaskState.Status.WaitingForUser || PhoneTakeover.of(context).pending.value != null) return null
        val app = _display.value?.let { d -> runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull() }
        val note = manual.end(app) ?: return null
        val back = beforeManual?.takeIf { it != PhoneTaskState.Status.TakenOver } ?: PhoneTaskState.Status.Idle
        beforeManual = null
        _state.update { if (it.status == PhoneTaskState.Status.TakenOver) it.copy(status = back, reason = null) else it }
        consent.audit("manual takeover end pkg=${app ?: "?"}")
        return note
    }

    /** One user input from the preview, injected into the agent display only while the user has taken over. */
    suspend fun manualInput(kind: ManualTakeover.Input, inject: suspend (IHoshinoPhoneShell, Int) -> Boolean): Boolean = withContext(Dispatchers.IO) {
        PhoneTakeover.of(context).userInput {
            if (manual.aiMayAct || control.busy() || locked()) return@userInput false
            val shell = services.shell.value ?: return@userInput false
            val id = agentDisplayId()?.takeIf { it > 0 } ?: return@userInput false
            val ok = runCatching { inject(shell, id) }.getOrDefault(false)
            if (ok) manual.record(kind)
            ok
        }
    }

    internal fun startWaitingForUser(sessionId: String, reason: String): Boolean {
        if (!manual.begin(sessionId, _state.value.app)) return false
        _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.WaitingForUser, reason = reason) }
        return true
    }

    internal fun endWaitingForUser(sessionId: String) {
        val app = _display.value?.let { d -> runCatching { services.shell.value?.topPackage(d.displayId) }.getOrNull() }
        manual.end(app)
        _state.update {
            if (it.sessionId == sessionId && it.status == PhoneTaskState.Status.WaitingForUser) {
                it.copy(status = PhoneTaskState.Status.Working, reason = null)
            } else it
        }
    }

    fun agentDisplayId(): Int? = _display.value?.displayId

    /** The idle agent display is released after [IDLE_MS] so it costs nothing between tasks. */
    private fun touchIdle() {
        idleJob?.cancel()
        idleJob = scope.launch { delay(IDLE_MS); lock.withLock { if (_state.value.status == PhoneTaskState.Status.Idle && viewers == 0) release(null) } }
    }

    // ---------- m2.9.3: in-app virtual screen ----------

    /** An in-app page / picture-in-picture shows the display: it is not released for idleness meanwhile. */
    fun retainViewer() { viewers++ }

    /** The page / PiP went away (or to the background); an idle display is released after [IDLE_MS] as before. */
    fun releaseViewer() {
        viewers = (viewers - 1).coerceAtLeast(0)
        if (viewers == 0) touchIdle()
    }

    /**
     * 「启动虚拟屏」 without a task: creates the agent display (same guards as a task: Android 13+, accessibility on, helper
     * running). Returns null on success, else the reason to show. The display is empty until an app is opened on it.
     */
    suspend fun openViewer(): String? = try {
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
    suspend fun userLaunch(pkg: String): Boolean {
        if (pkg == context.packageName) return false
        return manualInput(ManualTakeover.Input.Launch) { sh, id -> sh.startApp(id, pkg) == 0 }
    }

    /** Launcher apps for the in-app 「打开 App」 list (labels and packages only). */
    fun launcherApps(): List<PhoneApps.App> = PhoneApps.list(context)

    /** In-app picture input (display pixels), injected only while the user has taken over (same seam as the floating panel). */
    suspend fun userTap(x: Int, y: Int): Boolean = manualInput(ManualTakeover.Input.Tap) { sh, id -> sh.injectTap(id, x, y) }

    suspend fun userLongPress(x: Int, y: Int, holdMs: Long): Boolean = manualInput(ManualTakeover.Input.LongPress) { sh, id ->
        sh.injectStroke(id, intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, holdMs.coerceIn(PreviewGeometry.LONG_PRESS_MS, PreviewGeometry.MAX_STROKE_MS)))
    }

    suspend fun userSwipe(xs: IntArray, ys: IntArray, ts: LongArray): Boolean = manualInput(ManualTakeover.Input.Swipe) { sh, id -> sh.injectStroke(id, xs, ys, ts) }

    /** Allowed navigation keys only (the helper refuses others: never power / volume / home). */
    suspend fun userKey(code: Int): Boolean = manualInput(ManualTakeover.Input.Key) { sh, id -> sh.injectKey(id, code) }

    /**
     * Text from the in-app input box: printable text key by key, anything else (Chinese) through the helper's borrowed
     * clipboard + Ctrl+V, restored right after (the user's clipboard is never left changed). The text is never logged.
     */
    suspend fun userType(text: String): Boolean = manualInput(ManualTakeover.Input.Text) { sh, id ->
        if (dev.hoshino.bridge.phone.shell.ShellText.typeable(text) && sh.injectText(id, text) == dev.hoshino.bridge.phone.shell.ShellText.TEXT_TYPED) true
        else if (text.length > dev.hoshino.bridge.phone.shell.ShellText.MAX_CHARS || sh.setClipText(text) != 1) false
        else try { sh.injectCtrlKey(id, android.view.KeyEvent.KEYCODE_V).also { delay(300) } } finally { runCatching { sh.restoreClip() } }
    }

    private fun status(): JSONObject {
        val sdk = Build.VERSION.SDK_INT
        val a11y = PhoneAccessibilityService.instance.value != null
        val shell = services.shell.value
        return JSONObject().put("ok", true).put("sdk", sdk).put("supported", sdk >= PhoneServices.MIN_SDK)
            .put("own_focus", sdk >= 34).put("accessibility", a11y).put("helper", shell != null).put("channel", services.channel.value.name)
            .put("ocr", ocr?.ready == true)
            .put("ready", sdk >= PhoneServices.MIN_SDK && a11y && shell != null)
            .put("task", _state.value.status.name)
            .put("visible_control",1)
            .put("preview_state", _display.value?.let { previewState(it).wire } ?: "no_display")
            .put("agent_display", _display.value?.let { d -> JSONObject().put("orientation", d.orientation.key).put("width", d.width).put("height", d.height).put("mode", _orientationMode.value.key).put("coordinates", "0..999 of the current orientation") } ?: JSONObject().put("mode", _orientationMode.value.key))
            .put("step_timing", telemetry.summary())
    }

    /** PH26: one report with helper, accessibility, display, focus and lock state. Package names only, no content. */
    private fun diagnose(): JSONObject {
        val c = consent.state.value
        return status().put("locked", device.refresh()).put("display", agentDisplayId() ?: JSONObject.NULL)
            .put("muted", JSONArray(PhoneLedger.mutedPackages(context)))
            .put("consent", JSONObject().put("confirmed", c.confirmed).put("accessibility", c.enableAccessibility).put("write_secure_settings", c.writeSecureSettings)
                .put("battery", c.batteryExemption).put("auto_wireless_debugging", c.autoWirelessDebugging).put("mute", c.muteAgentApps).put("allow_self", c.allowSelf))
            .put("ocr_models", OcrModels.state(context).name)
            .put("hint", if (Build.VERSION.SDK_INT == 33) "Android 13: the agent display has no own focus; typing may move focus away from the user's app" else JSONObject.NULL)
    }

    /** Main-screen read for "send what I see" (CU5); never acts on the main screen. */
    suspend fun readMainScreen(): Pair<ScreenSnapshot, Bitmap?> {
        val s = AndroidPhoneScreen(context, Display.DEFAULT_DISPLAY, { null }, null, { ocr })
        val snap = s.read()
        val frame = if (snap.secure) null else s.frame()
        return snap to frame
    }

    companion object {
        const val GRANT_MS = 120_000L
        const val WAKE_MS = 10 * 60_000L
        const val IDLE_MS = 5 * 60_000L
        /** Follow-App observation interval (two agreeing observations switch, see [OrientationFollower]). */
        const val FOLLOW_MS = 800L
        @Volatile private var instance: PhoneController? = null
        fun of(context: Context): PhoneController = instance ?: synchronized(this) { instance ?: PhoneController(context.applicationContext).also { instance = it } }
    }
}

/** Pure guard rules (AP7, RT14), unit-tested. */
object PhoneGuards {
    fun refuse(screenPackage: String?, ownPackage: String, allowSelf: Boolean, locked: Boolean, step: PhoneStep): String? = when {
        locked -> "locked: the phone is locked; actions wait until it is unlocked"
        !allowSelf && screenPackage == ownPackage && step.kind != StepKind.open_app && step.kind != StepKind.wait -> "own_app: Hoshino does not operate its own screens (allow it in 设置手机操作 if you really want this)"
        !allowSelf && step.kind == StepKind.open_app && step.app == ownPackage -> "own_app: Hoshino does not operate its own screens"
        else -> null
    }
}
