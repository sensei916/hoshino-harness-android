package app.hoshino.harness.phone

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * m2.11 悬浮球显示方式（用户需求：「桌面悬浮球可取消显示，或者有任务时智能显示、无任务时隐藏」）。
 *
 *  - [Smart]（默认）：只有手机任务真的在跑、或有事等你处理时才出现；任务结束闪一下 ✓ 后自动收起。
 *    会话还在思考 / 写字、但已经 [IDLE_GRACE_MS] 没碰手机时也收起，不再整轮常驻。
 *  - [Always]：一直显示（原「常驻悬浮胶囊」），没有任务时可以长按说话、在控制面板发此刻屏幕。
 *  - [Off]：从不显示。审批、提问、需要你接管照常走通知（胶囊不可见时通知自动用高优先级频道）。
 */
enum class BallMode(val label: String, val hint: String) {
    Smart("智能", "有任务才出现，做完自动收起"),
    Always("常驻", "一直显示，随时长按说话"),
    Off("关闭", "从不显示，需要你时发通知");

    fun next(): BallMode = entries[(ordinal + 1) % entries.size]
}

/** Pure visibility policy for the ball (no Android types; unit-tested in BallModeTest). */
object BallPolicy {
    /** Phone untouched this long while the turn still runs (model thinking / writing) ⇒ smart mode tucks the ball away. */
    const val IDLE_GRACE_MS = 45_000L
    /** How long the ✓ "done" state stays on the ball before smart mode hides it. */
    const val DONE_FLASH_MS = 1_600L

    data class Input(
        val mode: BallMode,
        /** Controller is not Idle (working, waiting for unlock, approval…). */
        val phoneActive: Boolean,
        /** Something waits on the user: approval, question, AI asks to take over, or a manual takeover is on. */
        val needsYou: Boolean,
        /** The session that last drove the phone still has a running turn. */
        val turnRunning: Boolean,
        /** Last phone step started / ended at (ms), null if never in this process. */
        val lastPhoneAt: Long?,
        /** The task finished at (ms) — drives the ✓ flash. */
        val finishedAt: Long?,
        /** User pressed 「本次隐藏」 for the task running now. */
        val snoozed: Boolean,
        /** The panel is open (never pulled away from under the finger). */
        val panelOpen: Boolean,
        val now: Long,
    )

    /** Whether the ball should be up. [Decision.recheckAt] says when the answer may flip without any other input. */
    data class Decision(val want: Boolean, val recheckAt: Long?, val done: Boolean)

    fun decide(i: Input): Decision {
        if (i.panelOpen && i.mode != BallMode.Off) return Decision(true, null, false)
        return when (i.mode) {
            BallMode.Off -> Decision(false, null, false)
            BallMode.Always -> Decision(true, null, flashing(i))
            BallMode.Smart -> smart(i)
        }
    }

    private fun flashing(i: Input) = i.finishedAt != null && i.now - i.finishedAt < DONE_FLASH_MS

    private fun smart(i: Input): Decision {
        // Things that need the user always win, even over 「本次隐藏」.
        if (i.needsYou) return Decision(true, null, false)
        if (i.snoozed) return Decision(false, null, false)
        if (i.phoneActive) return Decision(true, null, false)
        if (i.turnRunning && i.lastPhoneAt != null) {
            val until = i.lastPhoneAt + IDLE_GRACE_MS
            if (i.now < until) return Decision(true, until, false)
        }
        if (flashing(i)) return Decision(true, i.finishedAt!! + DONE_FLASH_MS, true)
        return Decision(false, null, false)
    }
}

class PhoneBallMode private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(load(context))
    val mode: StateFlow<BallMode> = _mode.asStateFlow()

    private fun load(context: Context): BallMode {
        prefs.getString(KEY, null)?.let { s -> BallMode.entries.firstOrNull { it.name == s }?.let { return it } }
        // Migrate m2.8–m2.10 「常驻悬浮胶囊」 consent item.
        val always = context.getSharedPreferences("phone_consent", Context.MODE_PRIVATE).getBoolean("capsuleAlways", false)
        return if (always) BallMode.Always else BallMode.Smart
    }

    fun set(m: BallMode) {
        if (m == _mode.value) return
        prefs.edit().putString(KEY, m.name).apply()
        _mode.value = m
    }

    fun cycle(): BallMode = _mode.value.next().also { set(it) }

    companion object {
        private const val KEY = "ballMode"
        @Volatile private var instance: PhoneBallMode? = null
        fun of(context: Context): PhoneBallMode = instance ?: synchronized(this) { instance ?: PhoneBallMode(context.applicationContext).also { instance = it } }
    }
}
