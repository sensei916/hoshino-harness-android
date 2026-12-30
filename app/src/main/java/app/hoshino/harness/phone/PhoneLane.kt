package app.hoshino.harness.phone

import android.content.Context
import android.os.SystemClock
import app.hoshino.harness.phone.ocr.OcrModels
import app.hoshino.harness.phone.ocr.PhoneOcr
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
import app.hoshino.harness.phone.PhoneTrace.Phase
import java.util.concurrent.ConcurrentHashMap
import app.hoshino.harness.phone.PhoneController.Companion.FOLLOW_MS

/** 只由本通道对应的控制器持有，调度、权限和显示代际检查共用同一份状态。 */
internal class PhoneLane(
    val controller: PhoneController,
    val context: Context,
    val laneId: Int,
    val pool: VirtualDisplayPool,
    val liveStream: LiveScreenStream,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Application context (m2.9.3: for the in-app virtual screen helpers). */
    val appContext: Context get() = context
    val services get() = PhoneServices.of(context)
    val consent get() = PhoneConsent.of(context)
    val lock = Mutex()
    internal val locator by lazy { HybridLocator(context) }
    val _state = MutableStateFlow(PhoneTaskState())
    val state: StateFlow<PhoneTaskState> = _state.asStateFlow()
    val _display = MutableStateFlow<AgentDisplay?>(null)
    /** The agent display while it exists (frames for the capsule / picture-in-picture). */
    val display: StateFlow<AgentDisplay?> = _display.asStateFlow()
    var screen: AndroidPhoneScreen? = null
    var owner: String? = null
    val shown = ConcurrentHashMap<String, ScreenSnapshot>()
    var screenMisses = 0
    val grants = ConcurrentHashMap<String, Long>()
    val dispatches = PhoneDispatches()
    var idleJob: Job? = null
    /** A-7: recent step timings (numbers and step kinds only) for `phone_status` and the benchmark. */
    val telemetry = StepTelemetry()
    val ocr: PhoneOcr? get() = OcrModels.engine(context)
    /** Floating-panel takeover: while active every agent action waits (AI paused) and only the user's input goes in. */
    val manual = ManualTakeover()
    @Volatile var beforeManual: PhoneTaskState.Status? = null
    val shapePrefs = context.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
    var debugSteps: Boolean
        get() = shapePrefs.getBoolean("debug-steps", false)
        set(enabled) { shapePrefs.edit().putBoolean("debug-steps", enabled).apply() }
    val _orientationMode = MutableStateFlow(OrientationMode.of(shapePrefs.getString("orientation", null)))
    /** m2.9.2: 竖屏 / 横屏 / 跟随 App for the agent display (panel control, persisted). */
    val orientationMode: StateFlow<OrientationMode> = _orientationMode.asStateFlow()
    val frameSizes = setOf(50, 75, 100)
    val _resolution = MutableStateFlow(shapePrefs.getInt("resolution-percent", 100).takeIf { it in frameSizes } ?: 100)
    val resolution = _resolution.asStateFlow()
    val follower = OrientationFollower()
    private var followJob: Job? = null
    /** m2.9.3: in-app virtual screen pages / picture-in-picture currently showing the display (keeps it from idling out). */
    @Volatile var viewers = 0
    private val _taskSince = MutableStateFlow<Long?>(null)
    /** m2.9.3: when the current phone task became active (elapsed time in the in-app page), null while idle. */
    val taskSince: StateFlow<Long?> = _taskSince.asStateFlow()
    /** m2.10: screen on/off + keyguard, shared with the capsule. */
    val device: DeviceState = DeviceState.of(context)
    val stopTicks = MutableStateFlow(0L)
    val unlockGate = LockGate(device.locked, { SystemClock.elapsedRealtime() })
    private val awake = KeepAwake(ScreenDimWakeLock(context), scope)
    init {
        scope.launch {
            _state.map { it.status != PhoneTaskState.Status.Idle }.distinctUntilChanged().collect { active ->
                _taskSince.value = if (active) _taskSince.value ?: SystemClock.elapsedRealtime() else null
            }
        }
        // m2.9: a foreground service (with its ongoing notice) lives exactly as long as the agent display.
        if (laneId == 1) scope.launch {
            pool.displays.map { it.isNotEmpty() }.distinctUntilChanged().collect { exists ->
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
    internal val trace = PhoneTrace(SystemClock::elapsedRealtimeNanos)
    internal val guide = MutableStateFlow<GuideScene?>(null)
    val previewPresence = PreviewPresence()
    data class SentImage(val sessionId: String, val displayId: Int, val generation: Long, val seq: Long, val delta: VisualDelta?)
    var lastImage: SentImage? = null
    @Volatile var inputInFlight = false
    /** Port wrapper: user takeover/stop checks, cursor aim/pulse, trace marks, and local audit. */
    inner class GuardedPort(private val inner: AndroidPhoneScreen, private val sessionId: String, private val callStart: Long, private val ticket: PhoneDispatches.Ticket?) : PhonePort by inner {
        private val display = _display.value
        private val generation = display?.generation
        var moving: MovingTargetGuard? = null
        fun stopped(): String? = ticket?.stopped(manual) ?: when {
            display == null || display !== _display.value || display.generation != generation -> "display changed"
            else -> null
        }

        override suspend fun read(): ScreenSnapshot = inner.read().also { trace.mark(Phase.TREE) }
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
            // The user took over mid-batch: this step is not done; the runner stops and re-reads (the note rides on the result).
            stopped()?.let { return ActionOutcome(false, it) }
            // m2.10: locked mid-batch → wait for unlock within this call's budget, then do the step; otherwise stop honestly.
            if (locked()) {
                val o = unlockGate.await(sessionId, callStart, ::stopped, stopTicks, onWaiting = { waiting ->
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
            val d = display ?: return ActionOutcome(false, "no agent display")
            fun allowed() = stopped() == null && !locked()
            if (!allowed()) return ActionOutcome(false, stopped() ?: "display changed")
            if (moving?.accepts(step, target, inner.last) == false)
                return ActionOutcome(false, "moving target changed scope or did not move")
            val pt = TapGeometry.point(step, target, d.width, d.height)
            if (pt != null) pointAt(d, pt.first, pt.second, teaching = false, dispatch = false)
            trace.mark(Phase.DISPATCH)
            inputInFlight = true
            val out = try {
                inner.perform(step, target, ::allowed).also { if (it.ok) trace.mark(Phase.ACCEPTED) }
            } finally {
                inputInFlight = false
                trace.mark(Phase.DRAINED)
            }
            if (out.ok && pt != null && allowed())
                pointAt(d, pt.first, pt.second, teaching = false, dispatch = true)
            if (step.retry == null) _state.update {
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
    /** m2.21：会话第一次进入某 App 时，把 App 知识库里该 App 的经验直接附在结果里（省一次 phone_app_note_get 往返）。 */
    val appNotes = AppNotesInjector()
}
