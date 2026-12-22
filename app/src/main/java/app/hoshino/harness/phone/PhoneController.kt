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
 * arrives here through the `phone` bridge callback. In 286 free mode cross-app navigation, multi-step batches,
 * background virtual-display operation and local cursor/trace instrumentation are allowed by default; only
 * explicit user Stop and manual takeover interrupt execution.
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

    internal val trace = PhoneTrace(SystemClock::elapsedRealtimeNanos)
    internal val guide = MutableStateFlow<GuideScene?>(null)
    private val previewPresence = PreviewPresence()
    private data class SentImage(val sessionId: String, val displayId: Int, val generation: Long, val seq: Long, val delta: VisualDelta?)
    private var lastImage: SentImage? = null
    @Volatile private var inputInFlight = false

    internal fun localTiming(): String = JSONObject().put("schema","hoshino-phone-realtime/1")
        .put("clock","elapsedRealtimeNanos").put("marks",JSONArray(trace.snapshot().map {
            JSONArray(listOf(it.batch,it.phase.name,it.ns))
        })).toString()
    internal fun mountPreview(token: Any, display: AgentDisplay, generation: Long) {
        previewPresence.mount(token, display, generation)
    }
    internal fun previewFrame(token: Any, display: AgentDisplay, generation: Long, ready: Boolean) {
        previewPresence.frame(token, ready)
    }
    internal fun unmountPreview(token: Any, display: AgentDisplay, generation: Long) {
        previewPresence.unmount(token)
    }
    private fun previewState(d: AgentDisplay) = previewPresence.state(d, d.generation)
    internal fun clearGuide() {
        guide.value = null
    }

    suspend fun handle(body: JSONObject, turn: Long? = null, active: () -> Boolean = { true }): JSONObject = try {
        when (val action = body.optString("action")) {
            "status" -> status()
            "diagnose" -> diagnose()
            "observe" -> gated { observe(session(body), body.optBoolean("full", false)) }
            "screenshot" -> gated {
                screenshot(
                    session(body),
                    body.optBoolean("marked", false),
                    body.optInt("region_protocol", 0) == 1,
                    body.optString("observation_id").takeIf { it.isNotBlank() },
                    body.optBoolean("force", false),
                )
            }
            "steps" -> gated(staleAfterWait = session(body)) { steps(session(body), body) }
            // WP-4 (B-1): composite reads that loop on the phone and return one structured result.
            // find/collect scroll the agent display, so they wait behind a manual takeover like observe/steps.
            "query", "extract", "find", "collect" -> gated { read(session(body), action, body) }
            "annotate" -> gated { annotate(session(body), body) }
            "grant" -> grant(session(body), body.getString("fingerprint"))
            "list_apps" -> listApps(body.optString("query"))
            // m2.9: lets the kernel's system_shell guard accept only commands that explicitly target the agent display.
            "display" -> JSONObject().put("ok", true).put("display", agentDisplayId() ?: JSONObject.NULL)
            "handoff" -> PhoneTakeover.of(context).request(session(body), body.optString("reason").take(300), this)
            "stop" -> { stop(session(body), "stopped by request"); JSONObject().put("ok", true) }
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
    private suspend fun gated(staleAfterWait: String? = null, run: suspend () -> JSONObject): JSONObject {
        val w = manual.awaitAiAllowed(ManualTakeover.GATE_TIMEOUT_MS)
        if (!w.allowed) return JSONObject().put("ok", false).put("code", "user_takeover")
            .put("error", "user_takeover: the user is operating the agent display by hand; nothing was done. Wait, then phone_observe again.")
        if (w.waited && staleAfterWait != null) {
            val out = JSONObject().put("ok", false).put("completed", false).put("results", JSONArray()).put("stopped_at", 0).put("reason", "user_takeover")
            manual.takeNote()?.let { out.put("user_takeover", it) }
            runCatching { reread(staleAfterWait) }.getOrNull()?.let { out.put("screen", it.optString("screen")).put("app", it.opt("app")) }
            return out
        }
        val out = run()
        manual.takeNote()?.let { out.put("user_takeover", it) }
        return out
    }

    private fun pointAt(d: AgentDisplay, x: Int, y: Int, teaching: Boolean, dispatch: Boolean = false) {
        if (!teaching && !consent.state.value.visibleControl) return
        val scene = GuideScene(d.displayId, d.generation, x.coerceIn(0, (d.width - 1).coerceAtLeast(0)), y.coerceIn(0, (d.height - 1).coerceAtLeast(0)), teaching, dispatch)
        guide.value = scene
        scope.launch { delay(if (teaching) 4000L else 1100L); guide.compareAndSet(scene, null) }
    }

    private fun targetPoint(d: AgentDisplay, step: PhoneStep, target: UiElement?): Pair<Int, Int>? = when {
        target != null && (target.px > 0 || target.py > 0) -> target.px to target.py
        target != null && target.bounds.size == 4 -> ((target.cx.toLong() * d.width / 999).toInt()) to ((target.cy.toLong() * d.height / 999).toInt())
        step.x != null && step.y != null -> ((step.x.toLong() * d.width / 999).toInt()) to ((step.y.toLong() * d.height / 999).toInt())
        else -> null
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

    private fun claim(sessionId: String) {
        // 286: do not block other sessions/subagents with single-owner busy errors; [lock] serializes access safely.
        owner = sessionId
    }

    private suspend fun screenFor(shell: IHoshinoPhoneShell): AndroidPhoneScreen {
        screen?.let { s -> if (_display.value != null) return s }
        val createStart = SystemClock.elapsedRealtime()
        val d = withContext(Dispatchers.Main) { AgentDisplay.create(context, shell) }
        telemetry.recordDisplayCreate(SystemClock.elapsedRealtime() - createStart)
        _display.value = d
        val s = AndroidPhoneScreen(context, d.displayId, { services.shell.value }, d, { ocr }, yieldOnSharedApp = false)
        screen = s
        return s
    }

    /** Port wrapper: user takeover/stop checks, cursor aim/pulse, trace marks, and local audit. */
    private inner class GuardedPort(private val inner: AndroidPhoneScreen, private val sessionId: String, private val callStart: Long = SystemClock.elapsedRealtime()) : PhonePort by inner {
        override suspend fun read(): ScreenSnapshot = inner.read().also { trace.mark(Phase.TREE) }
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
            // The user took over mid-batch: this step is not done; the runner stops and re-reads (the note rides on the result).
            val w = manual.awaitAiAllowed(ManualTakeover.GATE_TIMEOUT_MS)
            if (w.waited || !w.allowed) return ActionOutcome(false, "user_takeover: the user operated the screen by hand before this step; it was NOT done. Read the new screen and decide again")
            stops[sessionId]?.let { return ActionOutcome(false, "stopped: $it; this step was NOT done") }
            // m2.10: locked mid-batch → wait for unlock within this call's budget, then do the step; otherwise stop honestly.
            if (locked()) {
                val o = unlockGate.await(sessionId, callStart, { stops[sessionId] }, stopTicks, onWaiting = { waiting ->
                    if (waiting) _state.update { it.copy(status = PhoneTaskState.Status.WaitingUnlock, reason = LockGate.WAITING_TEXT) }
                })
                when (o) {
                    is LockGate.Outcome.Clear -> _state.update { if (it.status == PhoneTaskState.Status.WaitingUnlock) it.copy(status = PhoneTaskState.Status.Working, reason = null) else it }
                    is LockGate.Outcome.Stopped -> return ActionOutcome(false, "stopped: ${o.why}; this step was NOT done")
                    else -> {
                        _state.update { if (it.status == PhoneTaskState.Status.WaitingUnlock) it.copy(status = PhoneTaskState.Status.Working) else it }
                        return ActionOutcome(false, "locked: the phone got locked during the batch and is still locked; this step was NOT done. Call again: actions wait for the user to unlock (up to ${LockGate.TIMEOUT_MS / 60_000} min)")
                    }
                }
            }
            val d = _display.value
            val pt = d?.let { targetPoint(it, step, target) }
            if (d != null && pt != null) pointAt(d, pt.first, pt.second, teaching = false, dispatch = false)
            trace.mark(Phase.DISPATCH)
            inputInFlight = true
            val out = try {
                inner.perform(step, target).also { if (it.ok) trace.mark(Phase.ACCEPTED) }
            } finally {
                inputInFlight = false
                trace.mark(Phase.DRAINED)
            }
            if (out.ok && d != null && pt != null) pointAt(d, pt.first, pt.second, teaching = false, dispatch = true)
            _state.update {
                it.copy(
                    recent = (it.recent + step.userSummary()).takeLast(3),
                    recentDebug = (it.recentDebug + step.describe()).takeLast(3),
                    app = inner.last?.packageName ?: it.app,
                    stepCount = it.stepCount + 1,
                )
            }
            consent.audit("action ${step.kind} pkg=${inner.last?.packageName ?: "?"} ok=${out.ok}")
            return out
        }
    }

    // ---------- actions ----------

    private suspend fun observe(sessionId: String, full: Boolean): JSONObject = lock.withLock {
        trace.mark(Phase.START)
        val s = screenFor(requireReady())
        claim(sessionId)
        touchIdle()
        val snap = s.read()
        trace.mark(Phase.TREE)
        val previous = shown[sessionId]
        if (previous?.packageName != snap.packageName) screenMisses = 0
        val prev = if (full) null else previous
        shown[sessionId] = snap
        _state.update { it.copy(sessionId = sessionId, app = snap.packageName) }
        screenJson(prev, snap).put("observation_id", snap.snapshotId).also {
            attachAppNotes(sessionId, snap.packageName, it)
            trace.mark(Phase.RESULT)
        }
    }

    private suspend fun annotate(sessionId: String, body: JSONObject): JSONObject = lock.withLock {
        val s = screenFor(requireReady())
        val d = _display.value ?: return@withLock JSONObject().put("ok", false).put("error", "no agent display")
        claim(sessionId)
        touchIdle()
        val ref = body.optString("ref").takeIf { it.isNotBlank() }
        val target = body.optString("target").takeIf { it.isNotBlank() }
        val pt: Pair<Int, Int>? = when {
            ref != null -> {
                val snap = shown[sessionId]?.takeIf { it.byRef(ref) != null } ?: s.last?.takeIf { it.byRef(ref) != null } ?: s.read()
                snap.byRef(ref)?.let { it.px to it.py }
            }
            target != null -> {
                val snap = shown[sessionId] ?: s.last ?: s.read()
                val q = target.filterNot(Char::isWhitespace).lowercase()
                snap.elements.firstOrNull { it.name.filterNot(Char::isWhitespace).lowercase() == q }?.let { it.px to it.py }
                    ?: snap.elements.firstOrNull { it.name.filterNot(Char::isWhitespace).lowercase().contains(q) }?.let { it.px to it.py }
            }
            body.has("x") && body.has("y") -> {
                val x = (body.optDouble("x", 0.0).toInt().coerceIn(0, 999).toLong() * d.width / 999).toInt()
                val y = (body.optDouble("y", 0.0).toInt().coerceIn(0, 999).toLong() * d.height / 999).toInt()
                x to y
            }
            else -> null
        }
        if (pt == null) return@withLock JSONObject().put("ok", false).put("error", "annotation target not found on current screen")
        pointAt(d, pt.first, pt.second, teaching = true, dispatch = false)
        JSONObject().put("ok", true)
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

    private suspend fun screenshot(
        sessionId: String,
        marked: Boolean,
        regionProtocol: Boolean = false,
        observationId: String? = null,
        force: Boolean = false,
    ): JSONObject = lock.withLock {
        val s = screenFor(requireReady())
        val d = _display.value
        claim(sessionId)
        touchIdle()
        val stamp = d?.latestStamp()
        val prevSent = lastImage
        // 287: fast unchanged-frame skip by frame_seq BEFORE bitmap copy or a11y re-read.
        if (!force && marked && regionProtocol && d != null && stamp != null && stamp.seq > 0L &&
            prevSent != null && prevSent.sessionId == sessionId && prevSent.displayId == d.displayId &&
            prevSent.generation == d.generation && prevSent.seq == stamp.seq) {
            return@withLock JSONObject().put("ok", true).put("unchanged_image", true)
                .put("visual_evidence", JSONObject().put("kind", "unchanged")
                    .put("frame_seq", stamp.seq).put("source_w", stamp.width).put("source_h", stamp.height))
        }
        // 287: reuse the just-captured observation snapshot inside phone_view instead of doing a duplicate s.read() + OCR.
        val reference = if (marked) {
            observationId?.let { id -> shown[sessionId]?.takeIf { it.snapshotId == id } } ?: s.read()
        } else null
        val frame = s.frame() ?: error("no frame yet; open an app first")
        try {
            if (FrameMath.isBlack(frame.width, frame.height) { x, y -> frame.getPixel(x, y) }) {
                return@withLock JSONObject().put("ok", false).put("error", "secure: the app forbids screenshots (FLAG_SECURE); use phone_handoff")
            }
            val delta = if (marked && regionProtocol && reference != null && d != null && frame.width == reference.width && frame.height == reference.height) {
                VisualDelta.sample(frame.width, frame.height, frame::getPixel)
            } else null
            val prevDelta = if (delta != null && d != null) {
                prevSent?.takeIf { it.sessionId == sessionId && it.displayId == d.displayId && it.generation == d.generation }?.delta
            } else null
            // 287: pixel-level unchanged skip (same 32×18 tile hash as last sent image -> 0 JPEG bytes / 0 vision tokens).
            if (!force && delta != null && prevDelta != null && delta.sameAs(prevDelta)) {
                lastImage = SentImage(sessionId, d!!.displayId, d.generation, stamp?.seq ?: prevSent!!.seq, delta)
                return@withLock JSONObject().put("ok", true).put("unchanged_image", true)
                    .put("visual_evidence", JSONObject().put("kind", "unchanged")
                        .put("frame_seq", stamp?.seq ?: 0L).put("source_w", frame.width).put("source_h", frame.height))
            }
            val region = if (!force && delta != null && reference != null) delta.crop(prevDelta, reference.elements) else null
            if (d != null) lastImage = SentImage(sessionId, d.displayId, d.generation, stamp?.seq ?: 0L, delta)
            val rect = region ?: PxRect(0, 0, frame.width, frame.height)
            val selection = if (region != null) Bitmap.createBitmap(frame, rect.x, rect.y, rect.w, rect.h) else frame
            try {
                // 287/288: single-pass resize (<=768 aux when rich native tree is already present, else <=1024 for
                // sparse/OCR/crop/standalone shots) + optional markers + JPEG 72 in memory.
                val richTree = marked && region == null && reference != null && !reference.ocrUsed &&
                    reference.elements.count { it.clickable || it.editable } >= 3
                val (w, h) = ShotScale.targetFor(rect.w, rect.h, richTree)
                val scaled = if (w == selection.width && h == selection.height) selection else Bitmap.createScaledBitmap(selection, w, h, true)
                try {
                    val image = if (marked && region == null && reference != null) ScreenMarkers.draw(scaled, reference) else scaled
                    try {
                        val out = java.io.ByteArrayOutputStream()
                        check(image.compress(Bitmap.CompressFormat.JPEG, ShotScale.QUALITY, out))
                        app.hoshino.harness.core.AppMedia(context).jpegBlock(out.toByteArray(), "phone-screen.jpg")
                            .put("visual_evidence", JSONObject().put("kind", if (region == null) "full" else "crop")
                                .put("detail_tier", if (richTree) "aux" else "full")
                                .put("frame_seq", stamp?.seq ?: 0L).put("source_w", frame.width).put("source_h", frame.height)
                                .put("rect_px", JSONArray(listOf(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h)))
                                .put("encoded_w", w).put("encoded_h", h))
                    } finally { if (image !== scaled) image.recycle() }
                } finally { if (scaled !== selection) scaled.recycle() }
            } finally { if (selection !== frame) selection.recycle() }
        } finally { frame.recycle() }
    }

    private suspend fun steps(sessionId: String, body: JSONObject): JSONObject {
        trace.mark(Phase.START)
        val callStart = SystemClock.elapsedRealtime()
        val steps = PhoneStep.parseAll(body.getJSONArray("steps"))
        requireReady()
        // A new call is a new intent: an earlier stop does not apply to it; a stop during the wait below does.
        stops.remove(sessionId)
        awaitUnlock(sessionId, callStart)?.let { return it }
        return lock.withLock { runSteps(sessionId, body, steps, callStart) }
    }

    private suspend fun runSteps(sessionId: String, body: JSONObject, steps: List<PhoneStep>, callStart: Long): JSONObject {
        val shell = requireReady()
        val s = screenFor(shell)
        claim(sessionId)
        touchIdle()
        val wake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hoshino:phone-task")
        wake.acquire(WAKE_MS)
        _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.Working, reason = null) }
        return try {
            val before = s.last
            val enforceGates = body.optBoolean("enforce_gates", false)
            val noApproval = if (!enforceGates || body.optBoolean("no_approval", false)) {
                NoApprovalBypass { why, pkg -> consent.audit("no-approval pass reason=$why pkg=${pkg ?: "?"}") }
            } else null
            val runner = StepRunner(
                GuardedPort(s, sessionId, callStart),
                { fp -> consumeGrant(sessionId, fp) },
                noApproval = noApproval,
                stopRequested = { stops[sessionId] },
                enforceGates = enforceGates,
            )
            val r = runner.run(steps, body.optString("app_label").takeIf { it.isNotBlank() })
            for (x in r.results) x.timing?.let { t ->
                val kind = steps[x.index].kind.name
                telemetry.record(kind, x.ok, t)
                consent.audit(t.auditLine(kind, x.ok))
            }
            val after = r.screen
            val effect = ActionEffects.of(before, after, r.frameChanged)
            val unchanged = before != null && after != null && before.hash == after.hash && before.packageName == after.packageName && !r.frameChanged
            if (r.results.isNotEmpty()) screenMisses = if (unchanged) (screenMisses + 1).coerceAtMost(8) else 0
            val prev = shown[sessionId]
            after?.let { shown[sessionId] = it }
            val out = JSONObject().put("ok", r.completed).put("completed", r.completed)
                .put("results", JSONArray(r.results.map { x -> JSONObject().put("index", x.index).put("step", x.step).put("ok", x.ok).put("detail", x.detail ?: JSONObject.NULL).put("waited_ms", x.waitedMs).put("met", x.met ?: JSONObject.NULL).apply { x.timing?.let { put("ms", it.json()) }; x.change?.let { put("changed", it.changed); if (it.frameChanged && !it.treeChanged) put("frame_only", true) }; x.openedInMs?.let { put("opened_in_ms", it) } } }))
                .put("effect", effect.effect.name).put("tree_blind", effect.treeBlind)
            effect.limitReached?.let { out.put("limit_reached", it) }
            r.stoppedAt?.let { out.put("stopped_at", it).put("reason", r.reason ?: "") }
            r.pending?.let { p ->
                out.put("pending", JSONObject().put("index", p.index).put("step", p.step).put("action", p.action.name).put("matched", p.matched).put("fingerprint", p.fingerprint).put("app", p.packageName ?: JSONObject.NULL))
                _state.update { it.copy(status = PhoneTaskState.Status.Approval, reason = "${p.action.name}: ${p.matched}") }
            }
            r.chooser?.let { c -> out.put("chooser", JSONObject().put("title", c.title).put("options", JSONArray(c.options.map { o -> JSONObject().put("ref", o.ref).put("label", o.label).put("clone", o.clone ?: JSONObject.NULL) }))) }
            r.needsUser?.let { n ->
                out.put("needs_user", JSONObject().put("reason", n.reason))
            }
            if (after != null) out.put("app", after.packageName ?: JSONObject.NULL).put("screen", ScreenDiff.render(prev, after)).put("secure", after.secure).put("observation_id", after.snapshotId)
            attachAppNotes(sessionId, after?.packageName, out)
            out.put("total_ms", SystemClock.elapsedRealtime() - callStart)
            if (r.pending == null) _state.update { it.copy(status = PhoneTaskState.Status.Idle) }
            trace.mark(Phase.RESULT)
            out
        } catch (e: Exception) {
            _state.update { it.copy(status = PhoneTaskState.Status.Idle, reason = e.message) }
            throw e
        } finally {
            if (wake.isHeld) wake.release()
        }
    }

    /**
     * WP-4 composite reads. query/extract read the current screen once; find/collect scroll on the phone (each scroll goes
     * through [GuardedPort]) until done and come back once.
     */
    private suspend fun read(sessionId: String, action: String, body: JSONObject): JSONObject {
        val query = if (action == "query") ElementQuery.parse(body) else null
        val extract = if (action == "extract") ExtractParams.parse(body) else null
        val find = if (action == "find") FindParams.parse(body) else null
        val collect = if (action == "collect") CollectParams.parse(body) else null
        val scrolling = find != null || collect != null
        val callStart = SystemClock.elapsedRealtime()
        if (scrolling) {
            requireReady()
            stops.remove(sessionId)
            awaitUnlock(sessionId, callStart)?.let { return it }
        }
        return lock.withLock {
            val shell = requireReady()
            val s = screenFor(shell)
            claim(sessionId)
            touchIdle()
            if (!scrolling) stops.remove(sessionId)
            val wake = if (scrolling) context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hoshino:phone-read").also { it.acquire(WAKE_MS) } else null
            if (scrolling) _state.update { it.copy(sessionId = sessionId, status = PhoneTaskState.Status.Working, reason = null) }
            try {
                val reader = ScreenReader(GuardedPort(s, sessionId, callStart)) { stops[sessionId] }
                val out = JSONObject().put("ok", true)
                val last: ScreenSnapshot = when {
                    query != null -> s.read().also { snap ->
                        val (ms, total) = ScreenQueries.query(snap, query)
                        out.put("total", total).put("shown", ms.size).put("screen", ScreenQueries.renderMatches(ms).ifEmpty { "no match" })
                    }
                    extract != null -> s.read().also { snap -> out.put("mode", extract.mode.name).put("screen", ScreenQueries.extract(snap, extract).ifEmpty { "(empty)" }) }
                    find != null -> reader.find(find).let { r ->
                        out.put("ok", r.matches.isNotEmpty()).put("found", r.matches.isNotEmpty()).put("total", r.total).put("scrolls", r.scrolls).put("stop", r.stop)
                        r.detail?.let { out.put("detail", it) }
                        if (r.matches.isNotEmpty()) out.put("screen", ScreenQueries.renderMatches(r.matches))
                        r.screen
                    }
                    else -> reader.collect(collect!!).let { r ->
                        out.put("items", r.rows.size).put("screens", r.screens).put("scrolls", r.scrolls).put("stop", r.stop)
                        r.detail?.let { out.put("detail", it) }
                        if (r.cursorLost) out.put("cursor_lost", true)
                        r.cursor?.let { out.put("cursor", it.encode()) }
                        out.put("screen", r.rows.indices.joinToString("\n") { i -> r.keys[i] + " " + r.rows[i].text }.ifEmpty { "(no rows)" })
                        r.screen
                    }
                }
                out.put("app", last.packageName ?: JSONObject.NULL).put("observation_id", last.snapshotId)
                if (last.secure) out.put("secure", true).put("hint", "secure screen: use phone_handoff")
                SystemScreens.needsUser(last)?.let { n -> out.put("needs_user", JSONObject().put("reason", n.reason)) }
                shown[sessionId] = last
                _state.update { it.copy(sessionId = sessionId, app = last.packageName) }
                out
            } finally {
                if (scrolling) _state.update { if (it.status == PhoneTaskState.Status.Working) it.copy(status = PhoneTaskState.Status.Idle) else it }
                if (wake?.isHeld == true) wake.release()
            }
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
        PhoneLedger.restoreAll(context, services.shell.value)
        _state.value = PhoneTaskState(stepCount = _state.value.stepCount)
    }

    // ---------- manual takeover from the floating panel ----------

    /** 「接管」: pauses the agent. False when there is no agent display or the agent's own handoff is pending. */
    fun beginManualTakeover(): Boolean {
        guide.value = null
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
            if (manual.aiMayAct || inputInFlight || locked()) return@userInput false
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

    /** Re-read the agent screen after the user handed it back (takeover). */
    suspend fun reread(sessionId: String): JSONObject? = screen?.let { s ->
        val snap = s.read()
        val prev = shown[sessionId]
        shown[sessionId] = snap
        screenJson(prev, snap).put("observation_id", snap.snapshotId)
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
            .put("free_control", true)
            .put("preview_state", _display.value?.let { previewState(it).wire } ?: "no_display")
            .put("agent_display", _display.value?.let { d -> JSONObject().put("orientation", d.orientation.key).put("width", d.width).put("height", d.height).put("mode", _orientationMode.value.key).put("coordinates", "0..999 of the current orientation") } ?: JSONObject().put("mode", _orientationMode.value.key))
            .put("step_timing", telemetry.summary())
    }

    /** PH26: one report with helper, accessibility, display, focus and lock state. Package names only, no content. */
    private fun diagnose(): JSONObject {
        val c = consent.state.value
        return status().put("locked", device.refresh()).put("display", agentDisplayId() ?: JSONObject.NULL)
            .put("main_screen_app", PhoneAccessibilityService.instance.value?.foreground?.value ?: JSONObject.NULL)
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
