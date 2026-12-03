package app.hoshino.harness.workbench

import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RecordedAction(
    val action: String,
    val target: String,
    val direction: String = "",
    val parameterInput: Boolean = false,
)
internal data class Walkthrough(
    val packageId: String,
    val label: String,
    val started: Long,
    val actions: List<RecordedAction> = emptyList(),
    val recording: Boolean = true,
    val displayId: Int = Display.DEFAULT_DISPLAY,
)
internal const val DEMO_LIMIT_MS = 10 * 60_000L

/** A local, short-lived trace. Stores resource IDs and navigation actions, never field text, screenshots or key presses. */
internal object Demonstration {
    private val data = MutableStateFlow<Walkthrough?>(null)
    val state = data.asStateFlow()
    private var lastRecorded = 0L

    @Synchronized fun start(id: String, label: String, displayId: Int = Display.DEFAULT_DISPLAY): Boolean {
        require(id.isNotBlank() && label.isNotBlank() && displayId >= 0)
        if (data.value != null) return false
        lastRecorded = 0L
        data.value = Walkthrough(id, label, SystemClock.elapsedRealtime(), displayId = displayId)
        return true
    }

    @Synchronized fun stop() {
        data.value = data.value?.copy(recording = false)
    }

    @Synchronized fun clear() { data.value = null }

    @Synchronized fun stopVirtual() {
        val demo = data.value ?: return
        if (demo.displayId != Display.DEFAULT_DISPLAY) stop()
    }

    @Synchronized fun observe(event: AccessibilityEvent, displayId: Int, manual: Boolean) {
        val session = data.value?.takeIf { it.recording } ?: return
        if (displayId != session.displayId || (displayId != Display.DEFAULT_DISPLAY && !manual)) return
        val now = SystemClock.elapsedRealtime()
        if (now - session.started >= DEMO_LIMIT_MS || session.actions.size >= 60) {
            stop()
            return
        }
        if (event.packageName?.toString() != session.packageId) return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> "tap"
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> "hold"
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scroll"
            else -> return
        }
        val node = event.source
        if (node?.isPassword == true) return
        val id = node?.viewIdResourceName
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_.]+:id/[A-Za-z0-9_]{1,120}")) }
            .orEmpty()
        if (kind != "scroll" && id.isBlank()) return
        val direction = if (kind == "scroll") {
            when {
                event.scrollDeltaY > 0 -> "down"
                event.scrollDeltaY < 0 -> "up"
                event.scrollDeltaX > 0 -> "right"
                event.scrollDeltaX < 0 -> "left"
                else -> return
            }
        } else ""
        val action = RecordedAction(kind, id, direction, kind == "tap" && node?.isEditable == true)
        if (session.actions.lastOrNull() == action && now - lastRecorded < 350) return
        data.value = session.copy(actions = session.actions + action)
        lastRecorded = now
    }
}

internal fun demonstrationPrompt(demo: Walkthrough): String = buildString {
    appendLine("请把我刚演示的流程整理为可复用的 Hoshino Skill。先说明适用条件、参数和停止条件，再经我确认使用 self_create_skill 保存。")
    appendLine("应用：${demo.label}（${demo.packageId}）。演示未录入输入内容。请把日期、数量、检索词等做成需要我确认的参数，缺失步骤请先提问。")
    val slots = demo.actions.filter { it.parameterInput }.map { it.target }.distinct()
    for ((index, action) in demo.actions.withIndex()) {
        append(index + 1).append(". ").append(action.label())
        if (action.target.isNotBlank()) append(" ").append(action.target)
        if (action.direction.isNotBlank()) append(" ").append(action.direction)
        if (action.parameterInput) append("（候选参数 ${slots.indexOf(action.target) + 1}，向我确认用途与值）")
        appendLine()
    }
}

internal fun RecordedAction.label(): String = when (action) {
    "tap" -> "点击"
    "hold" -> "长按"
    else -> "滚动"
}

/** Converts uniquely addressable demonstration events to the same macro used by the agent tool. */
internal fun demonstrationWorkflow(demo: Walkthrough): org.json.JSONObject? {
    if (demo.recording || demo.actions.isEmpty() || demo.actions.any { it.target.isBlank() }) return null
    val actions = mutableListOf(org.json.JSONObject().put("action", "open_app").put("app", demo.packageId))
    val inputs = LinkedHashMap<String, Int>()
    for (action in demo.actions) {
        val kind = if (action.action == "hold") "long_press" else action.action
        val step = org.json.JSONObject().put("action", kind).put("resource_id", action.target)
        if (action.direction.isNotBlank()) step.put("direction", action.direction)
        actions.add(step)
        if (action.parameterInput) {
            val number = inputs.getOrPut(action.target) { inputs.size + 1 }
            actions.add(org.json.JSONObject().put("action", "type").put("resource_id", action.target)
                .put("text", "\${input.field_$number}"))
        }
    }
    val groups = actions.chunked(app.hoshino.harness.phone.PhoneStep.MAX_STEPS).mapIndexed { index, rows ->
        org.json.JSONObject().put("id", "part_${index + 1}").put("tool", "phone_do_steps")
            .put("args", org.json.JSONObject().put("steps", org.json.JSONArray(rows)))
    }
    val id = "demo-" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
    return org.json.JSONObject().put("id", id).put("title", demo.label.take(80)).put("steps", org.json.JSONArray(groups))
}
