package app.hoshino.harness.workbench

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class UsageMark(val app: String, val activity: String, val time: Long, val opening: Boolean)
internal data class ForegroundUsage(val packageId: String, val label: String, val millis: Long)

internal fun foregroundTime(marks: Sequence<UsageMark>, start: Long, end: Long): Map<String, Long> {
    val windows = mutableMapOf<String, MutableSet<String>>()
    val openedAt = mutableMapOf<String, Long>()
    val totals = mutableMapOf<String, Long>()
    fun add(app: String, from: Long, until: Long) {
        val duration = (until.coerceAtMost(end) - from.coerceAtLeast(start)).coerceAtLeast(0)
        if (duration > 0) totals[app] = (totals[app] ?: 0L) + duration
    }
    for (mark in marks) {
        if (mark.time > end) break
        if (mark.app.isEmpty()) continue
        val active = windows.getOrPut(mark.app) { mutableSetOf() }
        if (mark.opening) {
            if (active.isEmpty()) openedAt[mark.app] = mark.time
            active.add(mark.activity)
        } else if (active.remove(mark.activity) && active.isEmpty()) {
            openedAt.remove(mark.app)?.let { add(mark.app, it, mark.time) }
        }
    }
    for ((app, from) in openedAt) add(app, from, end)
    return totals
}

internal object DeviceUsage {
    @Suppress("DEPRECATION")
    fun granted(context: Context): Boolean =
        context.getSystemService(AppOpsManager::class.java)
            ?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED

    fun read(context: Context, days: Int, limit: Int): List<ForegroundUsage> {
        require(days in 1..7) { "可查看最近 1 至 7 天的应用用量" }
        check(granted(context)) { "请先在 Hoshino 的「设备用量」页面打开系统使用情况访问权" }
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val first = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).minusDays(days.toLong() - 1)
        val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val earlier = first.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: error("系统未提供应用用量")
        val events = manager.queryEvents(earlier, now) ?: return emptyList()
        val activity = UsageEvents.Event()
        val marks = sequence {
            while (events.hasNextEvent() && events.getNextEvent(activity)) {
                val type = activity.eventType
                if (type == UsageEvents.Event.ACTIVITY_RESUMED || type == UsageEvents.Event.ACTIVITY_PAUSED || type == UsageEvents.Event.ACTIVITY_STOPPED) {
                    yield(UsageMark(activity.packageName.orEmpty(), activity.className.orEmpty(), activity.timeStamp,
                        type == UsageEvents.Event.ACTIVITY_RESUMED))
                }
            }
        }
        val pm = context.packageManager
        return foregroundTime(marks, start, now).entries.sortedByDescending { it.value }.take(limit.coerceIn(1, 100)).map { (app, duration) ->
            val label = runCatching { pm.getApplicationInfo(app, 0).loadLabel(pm).toString() }.getOrDefault(app)
            ForegroundUsage(app, label, duration)
        }
    }

    fun json(context: Context, days: Int): JSONObject = JSONObject().put("days", days).put("apps", JSONArray(read(context, days, 50).map {
        JSONObject().put("package", it.packageId).put("name", it.label).put("foreground_ms", it.millis)
    }))
}
