package app.hoshino.harness.phone

import android.content.Context
import android.graphics.Bitmap
import app.hoshino.harness.phone.ocr.PhoneOcr
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import app.hoshino.harness.phone.PhoneController.Companion.GRANT_MS
import app.hoshino.harness.phone.PhoneController.Companion.WAKE_MS
import app.hoshino.harness.phone.PhoneController.Companion.IDLE_MS
import app.hoshino.harness.phone.PhoneController.Companion.FOLLOW_MS

/**
 * The single execution entry for phone actions (RT13). Every tool call from the `android-phone` plugin
 * arrives here through the `phone` bridge callback. In 286 free mode cross-app navigation, multi-step batches,
 * background virtual-display operation and local cursor/trace instrumentation are allowed by default; only
 * explicit user Stop and manual takeover interrupt execution.
 */
class PhoneController private constructor(private val context: Context,internal val laneId:Int=1, shared:VirtualDisplayPool?=null) {
    private fun newLane(index:Int)=PhoneController(context,index,pool)
    val pool:VirtualDisplayPool=shared ?: VirtualDisplayPool(this,::newLane)
    val liveStream=LiveScreenStream()
    private val implementation = PhoneLane(this, context, laneId, pool, liveStream)
    val appContext: Context get() = implementation.appContext
    val state: StateFlow<PhoneTaskState> get() = implementation.state
    val display: StateFlow<AgentDisplay?> get() = implementation.display
    val telemetry get() = implementation.telemetry
    val ocr: PhoneOcr? get() = implementation.ocr
    val manual get() = implementation.manual
    internal val voiceStops: StateFlow<Long> get() = implementation.stopTicks
    internal fun voiceTarget(display: AgentDisplay) = VoiceTarget(implementation, display)
    var debugSteps: Boolean
        get() = implementation.debugSteps
        set(enabled) { implementation.debugSteps = enabled }
    val orientationMode: StateFlow<OrientationMode> get() = implementation.orientationMode
    val resolution get() = implementation.resolution
    val taskSince: StateFlow<Long?> get() = implementation.taskSince
    val device: DeviceState get() = implementation.device
    /** Panel pick. Fixed orientations apply at once; Follow-App applies from the next observation. */
    fun setOrientationMode(mode: OrientationMode) = implementation.setOrientationMode(mode)
    fun setResolution(percent: Int) = implementation.setResolution(percent)
    internal val trace get() = implementation.trace
    internal val guide get() = implementation.guide
    internal fun localTiming(): String = implementation.localTiming()
    internal fun mountPreview(token: Any, display: AgentDisplay, generation: Long) = implementation.mountPreview(token, display, generation)
    internal fun previewFrame(token: Any, display: AgentDisplay, generation: Long, ready: Boolean) = implementation.previewFrame(token, display, generation, ready)
    internal fun unmountPreview(token: Any, display: AgentDisplay, generation: Long) = implementation.unmountPreview(token, display, generation)
    internal fun clearGuide() = implementation.clearGuide()
    suspend fun handle(body: JSONObject, turn: Long? = null, active: () -> Boolean = { true }): JSONObject = implementation.handle(body, turn, active)
    fun stop(sessionId: String?, why: String, dispatchId: String? = null) = implementation.stop(sessionId, why, dispatchId)
    fun release(sessionId: String?) = implementation.release(sessionId)
    /** 「接管」: pauses the agent. False when there is no agent display or the agent's own handoff is pending. */
    fun beginManualTakeover(): Boolean = implementation.beginManualTakeover()
    /** 「交还」: the waiting agent action continues and gets the returned sentence. */
    fun endManualTakeover(): String? = implementation.endManualTakeover()
    /** One user input from the preview, injected into the agent display only while the user has taken over. */
    suspend fun manualInput(kind: ManualTakeover.Input, inject: suspend (IHoshinoPhoneShell, Int) -> Boolean): Boolean = implementation.manualInput(kind, inject)
    internal fun startWaitingForUser(sessionId: String, reason: String): Boolean = implementation.startWaitingForUser(sessionId, reason)
    internal fun endWaitingForUser(sessionId: String) = implementation.endWaitingForUser(sessionId)
    /** Re-read the agent screen after the user handed it back (takeover). */
    suspend fun reread(sessionId: String): JSONObject? = implementation.reread(sessionId)
    fun agentDisplayId(): Int? = implementation.agentDisplayId()
    /** An in-app page / picture-in-picture shows the display: it is not released for idleness meanwhile. */
    fun retainViewer() = implementation.retainViewer()
    /** The page / PiP went away (or to the background); an idle display is released after [IDLE_MS] as before. */
    fun releaseViewer() = implementation.releaseViewer()
    /**
     * 「启动虚拟屏」 without a task: creates the agent display (same guards as a task: Android 13+, accessibility on, helper
     * running). Returns null on success, else the reason to show. The display is empty until an app is opened on it.
     */
    suspend fun openViewer(): String? = implementation.openViewer()
    /** The user opens [pkg] on the display from the in-app page (a manual input: only while the user has taken over). */
    suspend fun userLaunch(pkg: String): Boolean = implementation.userLaunch(pkg)
    /** Launcher apps for the in-app 「打开 App」 list (labels and packages only). */
    fun launcherApps(): List<PhoneApps.App> = implementation.launcherApps()
    /** In-app picture input (display pixels), injected only while the user has taken over (same seam as the floating panel). */
    suspend fun userTap(x: Int, y: Int): Boolean = implementation.userTap(x, y)
    suspend fun userLongPress(x: Int, y: Int, holdMs: Long): Boolean = implementation.userLongPress(x, y, holdMs)
    suspend fun userSwipe(xs: IntArray, ys: IntArray, ts: LongArray): Boolean = implementation.userSwipe(xs, ys, ts)
    /** Allowed navigation keys only (the helper refuses others: never power / volume / home). */
    suspend fun userKey(code: Int): Boolean = implementation.userKey(code)
    /**
     * Text from the in-app input box: printable text key by key, anything else (Chinese) through the helper's borrowed
     * clipboard + Ctrl+V, restored right after (the user's clipboard is never left changed). The text is never logged.
     */
    suspend fun userType(text: String): Boolean = implementation.userType(text)
    /** Main-screen read for "send what I see" (CU5); never acts on the main screen. */
    suspend fun readMainScreen(): Pair<ScreenSnapshot, Bitmap?> = implementation.readMainScreen()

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
