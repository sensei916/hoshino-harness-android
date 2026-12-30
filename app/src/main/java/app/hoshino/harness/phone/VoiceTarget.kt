package app.hoshino.harness.phone

import android.view.KeyEvent
import dev.hoshino.bridge.voice.ScreenCommand
import dev.hoshino.bridge.voice.ScreenVoiceLabels
import dev.hoshino.bridge.voice.ScreenCommand.Kind
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** An utterance is a user gesture bound to exactly one display, owner, orientation and takeover. */
internal class VoiceTarget(private val lane: PhoneLane, private val display: AgentDisplay) {
    private val controller = lane.controller
    private val generation = display.generation
    private val takeover = lane.manual.generation
    private val stop = lane.stopTicks.value
    private val session = lane.state.value.sessionId
    private var startApp: String? = null
    suspend fun bind(): Boolean = withContext(Dispatchers.IO) {
        if (!current()) return@withContext false
        startApp = runCatching { lane.services.shell.value?.topPackage(display.displayId) }.getOrNull()
        current()
    }
    private val width = display.width
    private val height = display.height

    fun current() = isCurrent(display.displayId, generation, display.generation, stop, lane.stopTicks.value,
        takeover, lane.manual.generation, lane.display.value === display, session == lane.state.value.sessionId) &&
        lane.manual.active.value != null && !lane.inputInFlight && !lane.locked()

    private suspend fun check(cancelled: () -> Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        return !cancelled() && current()
    }

    /** Use the same manual input guard as touch. Revalidate immediately before each Binder call. */
    suspend fun apply(command: ScreenCommand, cancelled: () -> Boolean): Boolean {
        if (!check(cancelled)) return false
        return when (command.kind) {
            Kind.Back -> inject(ManualTakeover.Input.Key, cancelled) { sh, id -> sh.injectKey(id, KeyEvent.KEYCODE_BACK) }
            Kind.Swipe -> swipe(command, cancelled)
            Kind.Position -> {
                val x = (command.x * (width - 1) / 1000.0).roundToInt()
                val y = (command.y * (height - 1) / 1000.0).roundToInt()
                inject(ManualTakeover.Input.Tap, cancelled) { sh, id -> sh.injectTap(id, x, y) }
            }
            Kind.Open -> {
                val app = withContext(Dispatchers.IO) {
                    val list = controller.launcherApps()
                    if (!ScreenVoiceLabels.applicable(command, list.map { it.label })) null
                    else list.singleOrNull { norm(it.label) == norm(command.arg) }
                } ?: return false
                if (app.packageName == lane.context.packageName) return false
                inject(ManualTakeover.Input.Launch, cancelled) { sh, id -> sh.startApp(id, app.packageName) == 0 }
            }
            Kind.Tap, Kind.Hold, Kind.Type -> {
                val state = withContext(Dispatchers.IO) { lane.screen?.read() } ?: return false
                if (state.secure || (!startApp.isNullOrBlank() && state.packageName != startApp) || !check(cancelled) || state.width != width || state.height != height) return false
                if (command.kind == Kind.Type) {
                    val field = state.elements.singleOrNull { it.focused && it.editable && it.enabled }
                    if (startApp.isNullOrBlank() || field == null || field.password || command.arg.isBlank() ||
                        state.overlayPackages.isNotEmpty() || SystemScreens.needsUser(state) != null) return false
                    return lane.typeAtDisplay(command.arg) { id -> current() && !cancelled() && display.displayId == id && lane.services.shell.value?.topPackage(id) == startApp }
                }
                val shown = state.elements.filter { it.enabled && !it.hint && !it.password }.map { it.name }
                if (!ScreenVoiceLabels.applicable(command, shown)) return false
                val point = target(state, command.arg) ?: return false
                val x = point.px
                val y = point.py
                if (command.kind == Kind.Hold) inject(ManualTakeover.Input.LongPress, cancelled) { sh, id ->
                    sh.injectStroke(id, intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, 640))
                } else inject(ManualTakeover.Input.Tap, cancelled) { sh, id -> sh.injectTap(id, x, y) }
            }
            else -> false
        }
    }

    private suspend fun inject(kind: ManualTakeover.Input, cancelled: () -> Boolean,
            run: (dev.hoshino.bridge.phone.IHoshinoPhoneShell, Int) -> Boolean): Boolean {
        if (!check(cancelled)) return false
        return controller.manualInput(kind) { sh, id ->
            if (!current() || id != display.displayId || cancelled()) return@manualInput false
            if (!startApp.isNullOrBlank() && kind != ManualTakeover.Input.Launch && sh.topPackage(id) != startApp)
                return@manualInput false
            if (!current() || cancelled()) return@manualInput false
            run(sh, id)
        }
    }
    private suspend fun swipe(command: ScreenCommand, cancelled: () -> Boolean): Boolean {
        val pair = stroke(command.arg, width, height) ?: return false
        repeat(command.count.coerceIn(1, 3)) {
            if (it != 0) delay(160)
            if (!inject(ManualTakeover.Input.Swipe, cancelled) { sh, id ->
                sh.injectStroke(id, pair.first, pair.second, longArrayOf(0, 45, 90, 135, 180, 225, 270))
            }) return false
        }
        return true
    }

    companion object {
        fun isCurrent(id: Int, before: Long, after: Long, stopBefore: Long, stopAfter: Long, manualBefore: Long,
            manualAfter: Long, visible: Boolean, owned: Boolean) =
            id > 0 && before == after && stopBefore == stopAfter && manualBefore == manualAfter && visible && owned
        private fun norm(s: String) = s.trim().replace(Regex("\\s+"), "").lowercase()
        fun target(state: ScreenSnapshot, label: String): UiElement? {
            if (state.secure || label.isBlank()) return null
            return state.elements.singleOrNull {
                it.enabled && !it.password && !it.hint && norm(it.name) == norm(label) &&
                    it.px in 0 until state.width && it.py in 0 until state.height
            }
        }
        fun stroke(direction: String, width: Int, height: Int): Pair<IntArray, IntArray>? {
            if (width < 20 || height < 20 || direction !in listOf("上", "下", "左", "右")) return null
            val axis = if (direction == "上" || direction == "左") -1.0 else 1.0
            val vertical = direction == "上" || direction == "下"
            fun track(size: Int, moves: Boolean) = IntArray(7) { i ->
                ((size - 1) * (.5 + if (moves) axis * (i - 3) * .086 else 0.0)).roundToInt()
            }
            return track(width, !vertical) to track(height, vertical)
        }
    }
}
