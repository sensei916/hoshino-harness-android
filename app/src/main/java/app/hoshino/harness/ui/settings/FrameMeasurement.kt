package app.hoshino.harness.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.theme.HIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.ceil

internal fun framePercentile(ordered: List<Long>, percent: Double): Long? {
    if (ordered.isEmpty()) return null
    val position = ceil(ordered.size * percent).toInt().coerceIn(1, ordered.size)
    return ordered[position - 1]
}

@Suppress("DEPRECATION")
private suspend fun measureFrames(window: Window): JSONObject {
    val frequency = window.windowManager.defaultDisplay.mode.refreshRate
    val durations = LongArray(2400)
    var total = 0
    var reportsLost = 0
    val lock = Any()
    val callbacks = HandlerThread("window-frame-measurement").apply { start() }
    val listener = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
        val duration = frame.getMetric(FrameMetrics.TOTAL_DURATION)
        synchronized(lock) {
            if (duration > 0) {
                durations[total % durations.size] = duration
                total++
            }
            reportsLost += dropped
        }
    }
    try {
        window.addOnFrameMetricsAvailableListener(listener, Handler(callbacks.looper))
        delay(10_000)
    } finally {
        window.removeOnFrameMetricsAvailableListener(listener)
        callbacks.quitSafely()
    }
    return synchronized(lock) {
        val ordered = durations.take(minOf(total, durations.size)).sorted()
        JSONObject().put("refresh_hz", frequency.toDouble()).put("frames", ordered.size).put("callback_reports_lost", reportsLost)
            .put("p50_ms", framePercentile(ordered, .5)?.div(1_000_000.0))
            .put("p99_ms", framePercentile(ordered, .99)?.div(1_000_000.0))
            .put("under_8_3_ms", ordered.count { it < 8_300_000 })
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
internal fun FrameMeasurementRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val window = context.activity()?.window ?: return
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<JSONObject?>(null) }
    GroupCard {
        ListRow("记录帧耗时", icon = HIcons.Bolt,
            subtitle = if (running) "正在测量 10 秒，可滚动当前页面" else "记录刷新率、帧耗时和第 99 百分位",
            onClick = {
                if (!running) {
                    running = true
                    scope.launch { try { report = measureFrames(window) } finally { running = false } }
                }
            })
        report?.let { result ->
            val p99 = result.optDouble("p99_ms", -1.0)
            val details = if (p99 < 0) "未采到画面" else "${result.optInt("frames")} 帧 · P99 ${"%.2f".format(p99)} ms"
            ListRow(details, subtitle = "复制测量数据", showChevron = true, onClick = { copyToClipboard(context, result.toString(2)) })
        }
    }
}
