package app.hoshino.harness.workbench

import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.service.notification.Condition
import app.hoshino.harness.MainActivity
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

internal data class DailyQuietHours(val start: LocalTime, val end: LocalTime) {
    init { require(start != end) { "开始与结束时间需要不同" } }
    fun contains(time: LocalTime): Boolean = if (start < end) time >= start && time < end else time >= start || time < end

    fun next(now: ZonedDateTime): Instant = listOf(start, end).map { time ->
        val today = now.toLocalDate().atTime(time).atZone(now.zone)
        if (today.toInstant() > now.toInstant()) today.toInstant()
        else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone).toInstant()
    }.minOrNull()!!
}

/** Own the automatic rule so a schedule ending cannot turn off a user's other DND rules. */
internal object QuietHours {
    private fun prefs(context: Context) = context.getSharedPreferences("quiet-hours", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun id(context: Context) = Uri.parse("condition://${context.packageName}/daily-quiet-hours")
    fun granted(context: Context): Boolean = manager(context).isNotificationPolicyAccessGranted

    fun read(context: Context): DailyQuietHours? {
        val settings = prefs(context)
        val start = settings.getString("start", null) ?: return null
        val end = settings.getString("end", null) ?: return null
        return runCatching { DailyQuietHours(LocalTime.parse(start), LocalTime.parse(end)) }.getOrNull()
    }

    @Synchronized fun save(context: Context, hours: DailyQuietHours?) {
        val settings = prefs(context)
        val oldId = settings.getString("rule", null)
        val nm = manager(context)
        check(granted(context)) { "请先授予系统勿扰模式使用权" }
        if (hours == null) {
            oldId?.let { nm.removeAutomaticZenRule(it) }
            check(settings.edit().clear().commit()) { "无法清除勿扰计划" }
            alarms(context, null)
            return
        }
        val old = oldId?.let(nm::getAutomaticZenRule)
        val rule = AutomaticZenRule("Hoshino 定时勿扰", null, ComponentName(context, MainActivity::class.java),
            id(context), null, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
        val ruleId = if (old == null) nm.addAutomaticZenRule(rule) else {
            if (!old.isEnabled) check(nm.updateAutomaticZenRule(oldId, rule)) { "系统未能开启勿扰计划" }
            oldId
        }
        check(settings.edit().putString("rule", ruleId).putString("start", hours.start.toString())
            .putString("end", hours.end.toString()).commit()) { "无法保存勿扰计划" }
        sync(context)
    }

    @Synchronized fun sync(context: Context) {
        val hours = read(context) ?: return
        val rule = prefs(context).getString("rule", null) ?: return
        if (!granted(context)) return
        val nm = manager(context)
        if (nm.getAutomaticZenRule(rule)?.isEnabled != true) return
        val now = ZonedDateTime.now()
        val active = hours.contains(now.toLocalTime())
        nm.setAutomaticZenRuleState(rule, Condition(id(context), "Hoshino 定时勿扰",
            if (active) Condition.STATE_TRUE else Condition.STATE_FALSE))
        alarms(context, hours.next(now))
    }

    private fun alarms(context: Context, next: Instant?) {
        val alarm = context.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(context, 610, Intent(context, QuietHoursReceiver::class.java)
            .setAction("app.hoshino.harness.QUIET_HOURS"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarm.cancel(pending)
        if (next != null) alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), pending)
    }
}

class QuietHoursReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { QuietHours.sync(context) }
    }
}
