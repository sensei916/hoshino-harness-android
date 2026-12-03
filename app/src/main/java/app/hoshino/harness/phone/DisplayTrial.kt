package app.hoshino.harness.phone

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

internal enum class DisplaySetting(val command: String, val label: String) {
    Density("density", "屏幕密度"),
    Size("size", "分辨率");

    fun accepts(value: String): Boolean = value == "reset" || when (this) {
        Density -> value.matches(Regex("[0-9]{3}")) && value.toInt() in 160..640
        Size -> value.matches(Regex("[0-9]{3,4}x[0-9]{3,4}")) && value.split('x').let {
            val width = it[0].toInt()
            val height = it[1].toInt()
            minOf(width, height) in 480..2160 && maxOf(width, height) in 640..4320 &&
                maxOf(width, height) / minOf(width, height).toDouble() <= 3.2
        }
    }

    internal fun previous(output: String): String? {
        val shape = if (this == Density) "[0-9]{2,4}" else "[0-9]{2,5}x[0-9]{2,5}"
        val physical = Regex("^Physical $command: $shape$", RegexOption.MULTILINE).containsMatchIn(output)
        if (!physical) return null
        val overrides = output.lineSequence().filter { it.startsWith("Override $command:") }.toList()
        if (overrides.isEmpty()) return "reset"
        if (overrides.size != 1) return null
        return Regex("^Override $command: ($shape)$").matchEntire(overrides.single())?.groupValues?.get(1)
    }
}

internal data class PendingDisplayTrial(val id: String, val setting: DisplaySetting, val expires: Long)

/** The rollback runs in a detached device shell, independent of Activity and Android process lifetimes. */
internal object DisplayTrial {
    const val seconds = 15
    private val lock = Mutex()
    private val mutablePending = MutableStateFlow<PendingDisplayTrial?>(null)
    val pending = mutablePending.asStateFlow()

    internal fun directory(id: String): String {
        require(id.matches(Regex("[a-f0-9]{32}")))
        return "/data/local/tmp/hoshino-display-$id"
    }

    internal fun arm(setting: DisplaySetting, id: String, previous: String, candidate: String): String {
        require(setting.accepts(candidate))
        val shape = if (setting == DisplaySetting.Density) "[0-9]{2,4}" else "[0-9]{2,5}x[0-9]{2,5}"
        require(previous == "reset" || previous.matches(Regex(shape)))
        val dir = directory(id)
        val change = "wm ${setting.command}"
        val active = "/data/local/tmp/hoshino-display-active"
        val recover = "nohup /system/bin/sh -c 'sleep $seconds; if mkdir $dir/claim 2>/dev/null; then $change $previous; fi; rm -rf $dir; rmdir $active' </dev/null >$dir/watch.log 2>&1 &"
        return "umask 077; mkdir $active || exit 1; mkdir $dir || { rmdir $active; exit 1; }; $recover watchdog=\$!; " +
            "kill -0 \$watchdog 2>/dev/null || { rm -rf $dir; rmdir $active; exit 1; }; $change $candidate"
    }

    suspend fun start(context: Context, setting: DisplaySetting, value: String): TweaksRunner.Result = lock.withLock {
        if (!setting.accepts(value)) return@withLock TweaksRunner.Result(false, "参数超出可试用范围")
        val now = SystemClock.elapsedRealtime()
        if ((mutablePending.value?.expires ?: 0) > now) return@withLock TweaksRunner.Result(false, "已有一项显示设置正在试用")
        val status = TweaksRunner.run(context, "wm ${setting.command}")
        if (!status.ok) return@withLock TweaksRunner.Result(false, "无法读取原显示设置")
        val previous = setting.previous(status.output)
            ?: return@withLock TweaksRunner.Result(false, "无法识别原显示设置，已取消")
        if (previous == value) return@withLock TweaksRunner.Result(true, "已经是这个值")
        val id = UUID.randomUUID().toString().replace("-", "")
        val trial = PendingDisplayTrial(id, setting, SystemClock.elapsedRealtime() + seconds * 1000L)
        mutablePending.value = trial
        val result = TweaksRunner.run(context, arm(setting, id, previous, value))
        if (!result.ok) {
            mutablePending.value = null
            return@withLock TweaksRunner.Result(false, "设备未接受更改。已启动的试用会自动恢复。")
        }
        val current = TweaksRunner.run(context, "wm ${setting.command}")
        if (!current.ok || setting.previous(current.output) != value) {
            mutablePending.value = null
            return@withLock TweaksRunner.Result(false, "设备回读值与请求不一致，试用会自动恢复")
        }
        TweaksRunner.Result(true, "试用已开始，请在玩机页确认是否保留")
    }

    suspend fun confirm(context: Context, id: String): Boolean = lock.withLock {
        val active = mutablePending.value ?: return@withLock false
        if (active.id != id || SystemClock.elapsedRealtime() >= active.expires) return@withLock false
        val result = TweaksRunner.run(context, "mkdir ${directory(id)}/claim")
        if (result.ok) mutablePending.value = null
        result.ok
    }
}
