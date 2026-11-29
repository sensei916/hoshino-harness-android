package app.hoshino.harness.phone

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * m2.12 悬浮球「脸」与吸边（纯函数，无 Android 类型；单测见 BallFaceTest）。
 *
 *  - 球心文字：做完 ✓；等你处理 !；等解锁 🔒；正在操作时显示本次任务已做的步数（1…99，超出 99+）；其余 H。
 *    一眼就知道它在干活、干到哪了，不用点开面板（对标 Mika 悬浮窗只有状态色）。
 *  - 吸边半隐藏：球淡出后再往屏幕边缩进一半，只露半个圆，不挡 App 里的返回键/侧边按钮（对标 DSH Go/Mika 都没有）；
 *    需要你、面板打开、手指按下时立刻完整弹出。可在设置里关。
 */
object BallFace {
    fun label(done: Boolean, needsYou: Boolean, status: PhoneTaskState.Status, steps: Int): String = when {
        done -> "✓"
        needsYou -> "!"
        status == PhoneTaskState.Status.WaitingUnlock -> "🔒"
        status == PhoneTaskState.Status.Working && steps > 0 -> if (steps > 99) "99+" else steps.toString()
        else -> "H"
    }

    /** Text size (sp) so 1–3 characters fit a 52 dp ball. */
    fun textSp(label: String): Float = when (label.length) { 0, 1 -> 16f; 2 -> 14f; else -> 11f }

    /** Steps of the task running now: the controller's lifetime counter minus the value when this task began. */
    fun stepsOfTask(counter: Int, baseline: Int): Int = (counter - baseline).coerceAtLeast(0)

    /** Ball x for the remembered side; tucked = half the ball off screen. */
    fun dockX(left: Boolean, screenW: Int, ball: Int, tucked: Boolean): Int {
        val half = ball / 2
        return if (left) (if (tucked) -half else 0) else screenW - ball + (if (tucked) half else 0)
    }

    /** Tuck only when nothing needs the user, the panel is closed, no finger is on it, and the setting is on. */
    fun shouldTuck(enabled: Boolean, needsYou: Boolean, panelOpen: Boolean, touching: Boolean, done: Boolean): Boolean =
        enabled && !needsYou && !panelOpen && !touching && !done
}

/** 「吸边半隐藏」开关（默认开），和显示方式同一个 prefs。 */
class PhoneBallTuck private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
    private val _on = MutableStateFlow(prefs.getBoolean(KEY, true))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    fun set(v: Boolean) { prefs.edit().putBoolean(KEY, v).apply(); _on.value = v }

    companion object {
        private const val KEY = "ballTuck"
        @Volatile private var instance: PhoneBallTuck? = null
        fun of(context: Context): PhoneBallTuck = instance ?: synchronized(this) { instance ?: PhoneBallTuck(context.applicationContext).also { instance = it } }
    }
}
