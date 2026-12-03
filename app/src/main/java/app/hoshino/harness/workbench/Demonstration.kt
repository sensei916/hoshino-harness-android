package app.hoshino.harness.workbench

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RecordedAction(val action: String, val target: String, val direction: String = "")
internal data class Walkthrough(val packageId: String, val label: String, val started: Long, val actions: List<RecordedAction> = emptyList(), val recording: Boolean = true)
internal const val DEMO_LIMIT_MS = 10 * 60_000L

/** A local, short-lived trace. Stores resource IDs and navigation actions, never field text, screenshots or key presses. */
internal object Demonstration {
    private val data = MutableStateFlow<Walkthrough?>(null)
    val state = data.asStateFlow()
    private var lastRecorded = 0L

    @Synchronized fun start(id: String, label: String) {
        require(id.isNotBlank() && label.isNotBlank())
        lastRecorded = 0L
        data.value = Walkthrough(id, label, SystemClock.elapsedRealtime())
    }

    @Synchronized fun stop() {
        data.value = data.value?.copy(recording = false)
    }

    @Synchronized fun clear() { data.value = null }

    @Synchronized fun observe(event: AccessibilityEvent) {
        val session = data.value?.takeIf { it.recording } ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - session.started >= DEMO_LIMIT_MS || session.actions.size >= 60) {
            stop()
            return
        }
        if (event.packageName?.toString() != session.packageId) return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> "tap"
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scroll"
            else -> return
        }
        val id = event.source?.let { node -> node.viewIdResourceName.takeUnless { node.isPassword } }
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_.]+:id/[A-Za-z0-9_]{1,120}")) }
            .orEmpty()
        if (kind == "tap" && id.isBlank()) return
        val direction = if (kind == "scroll") {
            when {
                event.scrollDeltaY > 0 -> "down"
                event.scrollDeltaY < 0 -> "up"
                event.scrollDeltaX > 0 -> "right"
                event.scrollDeltaX < 0 -> "left"
                else -> return
            }
        } else ""
        val action = RecordedAction(kind, id, direction)
        if (session.actions.lastOrNull() == action && now - lastRecorded < 350) return
        data.value = session.copy(actions = session.actions + action)
        lastRecorded = now
    }
}

internal fun demonstrationPrompt(demo: Walkthrough): String = buildString {
    appendLine("请把我刚演示的流程整理为可复用的 Hoshino Skill。先说明适用条件、参数和停止条件，再经我确认使用 self_create_skill 保存。")
    appendLine("应用：${demo.label}（${demo.packageId}）。下面只包含稳定控件标识与滚动方向。演示未录入输入内容。请把日期、数量、检索词等做成需要我确认的参数，缺失步骤请先提问。")
    for ((index, action) in demo.actions.withIndex()) {
        append(index + 1).append(". ").append(if (action.action == "tap") "点击" else "滚动")
        if (action.target.isNotBlank()) append(" ").append(action.target)
        if (action.direction.isNotBlank()) append(" ").append(action.direction)
        appendLine()
    }
}
