package app.hoshino.harness.phone

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** m2.24 AI 通知管理（内核插件 android-tweaks → androidBridge 'notifications'）：status / list / dismiss / open / action / reply / grant。 */
object AgentNotifications {
    private fun component(ctx: Context) = ComponentName(ctx, HoshinoNotificationService::class.java)

    fun enabled(ctx: Context): Boolean =
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty().contains(component(ctx).flattenToString())

    private fun label(ctx: Context, pkg: String) = runCatching {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun row(ctx: Context, s: StatusBarNotification): NotificationDigest.Row {
        val n = s.notification; val e = n.extras
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val acts = n.actions.orEmpty()
        return NotificationDigest.Row(
            key = s.key, pkg = s.packageName, app = label(ctx, s.packageName),
            title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            text = NotificationDigest.redact(text), whenMs = s.postTime,
            ongoing = s.isOngoing, clearable = s.isClearable,
            actions = acts.map { it.title?.toString().orEmpty() },
            canReply = acts.any { a -> a.remoteInputs?.isNotEmpty() == true },
            group = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        )
    }

    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val op = body.optString("op")
        if (op == "grant") return@withContext grant(ctx)
        val svc = HoshinoNotificationService.instance
        if (op == "status" || svc == null) return@withContext JSONObject().put("enabled", enabled(ctx)).put("connected", svc != null)
            .also { if (svc == null) it.put("hint", "还没有通知权限：先调用 phone_notification_act op=grant（经系统通道自动授予），或让用户到 设置 → 通知使用权 打开 Hoshino。") }
        val all = svc.snapshot().toList()
        val rows = all.map { row(ctx, it) }
        when (op) {
            "list" -> {
                val f = NotificationDigest.filter(rows, body.optString("app"), body.optString("query"), body.optBoolean("include_ongoing", false), body.optInt("limit", 30))
                val arr = JSONArray()
                f.forEach { r ->
                    val o = JSONObject().put("key", r.key).put("app", r.app).put("title", r.title).put("text", r.text.take(400))
                        .put("age_min", ((System.currentTimeMillis() - r.whenMs) / 60000).coerceAtLeast(0))
                    if (r.actions.isNotEmpty()) o.put("actions", JSONArray(r.actions))
                    if (r.canReply) o.put("can_reply", true)
                    NotificationDigest.findCode(r.title + " " + r.text)?.let { o.put("code", it) }
                    arr.put(o)
                }
                JSONObject().put("total", rows.count { !it.ongoing }).put("shown", arr.length()).put("notifications", arr)
                    .put("by_app", JSONArray(NotificationDigest.byApp(rows.filter { !it.ongoing }).take(10).map { JSONObject().put("app", it.first).put("count", it.second) }))
            }
            "dismiss" -> {
                val t = NotificationDigest.toDismiss(rows, body.optString("key"), body.optString("app"))
                if (t.isEmpty()) return@withContext JSONObject().put("ok", true).put("dismissed", 0)
                if (t.size == 1) svc.cancelNotification(t[0].key) else svc.cancelNotifications(t.map { it.key }.toTypedArray())
                PhoneConsent.of(ctx).audit("notifications dismiss ${t.size}")
                JSONObject().put("ok", true).put("dismissed", t.size)
            }
            "open", "action", "reply" -> {
                val s = all.firstOrNull { it.key == body.optString("key") } ?: return@withContext JSONObject().put("error", "找不到这条通知（可能已被清除）：先 list 取最新 key")
                runCatching {
                    when (op) {
                        "open" -> (s.notification.contentIntent ?: return@withContext JSONObject().put("error", "这条通知没有可点开的入口")).send()
                        "action" -> {
                            val t = body.optString("title").trim()
                            val a = s.notification.actions.orEmpty().firstOrNull { it.title?.toString()?.contains(t, true) == true }
                                ?: return@withContext JSONObject().put("error", "没有名为「$t」的按钮")
                            a.actionIntent.send()
                        }
                        else -> {
                            val a = s.notification.actions.orEmpty().firstOrNull { it.remoteInputs?.isNotEmpty() == true }
                                ?: return@withContext JSONObject().put("error", "这条通知不支持直接回复")
                            val msg = body.optString("text"); if (msg.isBlank()) return@withContext JSONObject().put("error", "需要 text")
                            val ri = a.remoteInputs!!
                            val fill = Intent(); val bundle = android.os.Bundle()
                            ri.forEach { bundle.putCharSequence(it.resultKey, msg) }
                            RemoteInput.addResultsToIntent(ri, fill, bundle)
                            a.actionIntent.send(ctx, 0, fill)
                        }
                    }
                    PhoneConsent.of(ctx).audit("notifications $op " + s.packageName)
                    JSONObject().put("ok", true).put("app", label(ctx, s.packageName))
                }.getOrElse { JSONObject().put("error", "发送失败：" + (it.message ?: it.javaClass.simpleName)) }
            }
            else -> JSONObject().put("error", "unknown op")
        }
    }

    private suspend fun grant(ctx: Context): JSONObject {
        if (HoshinoNotificationService.instance != null) return JSONObject().put("ok", true).put("already", true)
        val c = component(ctx).flattenToShortString()
        val r = TweaksRunner.run(ctx, "cmd notification allow_listener $c")
        val deadline = System.currentTimeMillis() + 4000
        while (HoshinoNotificationService.instance == null && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(200)
        if (HoshinoNotificationService.instance != null) return JSONObject().put("ok", true)
        runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return JSONObject().put("ok", false).put("error", "自动授予没成功（" + r.output.take(120) + "），已打开通知使用权设置页，请让用户打开 Hoshino 的开关。")
    }
}
