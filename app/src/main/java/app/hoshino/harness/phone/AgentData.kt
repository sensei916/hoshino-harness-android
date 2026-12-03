package app.hoshino.harness.phone

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone as P
import android.provider.ContactsContract.Data as D
import android.provider.CalendarContract.Instances as I
import android.provider.CalendarContract.Calendars as C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** m2.30 AI 个人数据工具（内核插件 android-tweaks → androidBridge 'data' → phone_data）：联系人 / 通话记录 / 短信（只读）/ 日历（读写）/ 新建联系人。缺权限时经无线调试 pm grant 自动补，补不上如实说。 */
object AgentData {
    private fun granted(ctx: Context) = DataSpec.ALL_PERMS.filter { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
    private fun names(l: List<String>) = JSONArray(l.map { it.substringAfterLast('.') })

    private suspend fun ensure(ctx: Context, op: String): String? {
        var miss = DataSpec.missing(op, granted(ctx))
        if (miss.isEmpty()) return null
        TweaksRunner.run(ctx, miss.joinToString(" ; ") { "pm grant ${ctx.packageName} $it 2>/dev/null" } + " ; echo done")
        miss = DataSpec.missing(op, granted(ctx))
        return if (miss.isEmpty()) null else "缺权限：" + miss.joinToString { it.substringAfterLast('.') } +
            "。自动授权失败（无线调试未配对？）；让用户在 系统设置 → 应用 → Hoshino → 权限 里允许，或先完成手机操控配对后再试。"
    }

    private fun <T> query(ctx: Context, uri: Uri, proj: Array<String>, sel: String?, args: Array<String>?, order: String?, max: Int, f: (Cursor) -> T): List<T> {
        val out = ArrayList<T>()
        ctx.contentResolver.query(uri, proj, sel, args, order)?.use { c -> while (c.moveToNext() && out.size < max) out.add(f(c)) }
        return out
    }

    private fun JSONObject.long(k: String): Long? = if (has(k)) optLong(k) else null

    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val op = body.optString("op")
        val lim = DataSpec.limit(if (body.has("limit")) body.optInt("limit") else null)
        val now = System.currentTimeMillis()
        if (op == "status") return@withContext JSONObject().put("granted", names(granted(ctx).toList()))
            .put("missing", names(DataSpec.ALL_PERMS.filter { it !in granted(ctx) }))
        if (op == "grant") {
            DataSpec.NEED.keys.forEach { ensure(ctx, it) }
            PhoneConsent.of(ctx).audit("data grant")
            return@withContext JSONObject().put("ok", true).put("missing", names(DataSpec.ALL_PERMS.filter { it !in granted(ctx) }))
        }
        if (op == "usage") return@withContext runCatching {
            app.hoshino.harness.workbench.DeviceUsage.json(ctx, body.optInt("days", 1))
        }.getOrElse { JSONObject().put("error", it.message ?: "无法读取应用用量") }
        if (op !in DataSpec.NEED) return@withContext JSONObject().put("error", "不支持的 op：$op（contacts/contact_add/calls/sms/calendar/calendar_add/status/grant）")
        ensure(ctx, op)?.let { return@withContext JSONObject().put("error", it) }
        runCatching { run(ctx, op, body, lim, now) }
            .getOrElse { JSONObject().put("error", "读取失败：" + (it.message ?: it.javaClass.simpleName)) }
    }

    private fun run(ctx: Context, op: String, body: JSONObject, lim: Int, now: Long): JSONObject {
        val like = " LIKE ? ESCAPE '\\'"
        return when (op) {
            "contacts" -> {
                val q = body.optString("query").trim()
                val byNumber = q.count { it.isDigit() } >= 3
                val sel = when { q.isEmpty() -> null; byNumber -> "${P.NORMALIZED_NUMBER}$like OR ${P.NUMBER}$like"; else -> "${ContactsContract.Contacts.DISPLAY_NAME}$like" }
                val args = when { q.isEmpty() -> null; byNumber -> arrayOf(DataSpec.like(DataSpec.digits(q)), DataSpec.like(q)); else -> arrayOf(DataSpec.like(q)) }
                val rows = query(ctx, P.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME, P.NUMBER), sel, args, "${ContactsContract.Contacts.DISPLAY_NAME} COLLATE LOCALIZED ASC", lim * 3) {
                    it.getString(0).orEmpty() to it.getString(1).orEmpty() }
                val by = LinkedHashMap<String, MutableList<String>>()
                rows.forEach { (n, p) -> val l = by.getOrPut(n) { mutableListOf() }; if (l.none { DataSpec.sameNumber(it, p) }) l.add(p) }
                JSONObject().put("count", minOf(by.size, lim)).put("contacts", JSONArray(by.entries.take(lim).map { JSONObject().put("name", it.key).put("numbers", JSONArray(it.value)) }))
            }
            "calls" -> {
                val conds = ArrayList<String>(); val args = ArrayList<String>()
                DataSpec.callTypeCode(body.optString("type"))?.let { conds += "${CallLog.Calls.TYPE}=?"; args += it.toString() }
                body.long("since_ms")?.let { conds += "${CallLog.Calls.DATE}>=?"; args += it.toString() }
                body.optString("number").takeIf { it.isNotBlank() }?.let { conds += "${CallLog.Calls.NUMBER}$like"; args += DataSpec.like(DataSpec.digits(it).trimStart('+')) }
                val rows = query(ctx, CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                    conds.takeIf { it.isNotEmpty() }?.joinToString(" AND "), args.takeIf { it.isNotEmpty() }?.toTypedArray(), "${CallLog.Calls.DATE} DESC", lim) { c ->
                    JSONObject().put("number", c.getString(0).orEmpty()).put("name", c.getString(1).orEmpty()).put("type", DataSpec.callType(c.getInt(2)))
                        .put("time_ms", c.getLong(3)).put("duration", DataSpec.fmtDuration(c.getLong(4))) }
                JSONObject().put("count", rows.size).put("calls", JSONArray(rows))
            }
            "sms" -> {
                val conds = ArrayList<String>(); val args = ArrayList<String>()
                body.optString("address").takeIf { it.isNotBlank() }?.let { conds += "address$like"; args += DataSpec.like(it) }
                body.optString("query").takeIf { it.isNotBlank() }?.let { conds += "body$like"; args += DataSpec.like(it) }
                body.long("since_ms")?.let { conds += "date>=?"; args += it.toString() }
                val wantCode = body.optBoolean("code", false)
                val rows = query(ctx, Uri.parse(DataSpec.smsUri(body.optString("box"))), arrayOf("address", "body", "date", "type"),
                    conds.takeIf { it.isNotEmpty() }?.joinToString(" AND "), args.takeIf { it.isNotEmpty() }?.toTypedArray(), "date DESC", if (wantCode) 30 else lim) { c ->
                    val text = c.getString(1).orEmpty()
                    val j = JSONObject().put("from", c.getString(0).orEmpty()).put("text", NotificationDigest.redact(text).take(1000)).put("time_ms", c.getLong(2))
                        .put("box", if (c.getInt(3) == 2) "sent" else "inbox")
                    NotificationDigest.findCode(text)?.let { j.put("code", it) }
                    j }
                if (wantCode) {
                    val hit = rows.firstOrNull { it.has("code") }
                    JSONObject().put("code", hit?.optString("code") ?: JSONObject.NULL).put("from", hit?.optString("from") ?: JSONObject.NULL).put("time_ms", hit?.optLong("time_ms") ?: JSONObject.NULL)
                } else JSONObject().put("count", rows.size).put("messages", JSONArray(rows))
            }
            "calendar" -> {
                val (a, b) = DataSpec.calendarRange(body.long("from_ms"), body.long("to_ms"), now)
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, a); ContentUris.appendId(it, b) }.build()
                val rows = query(ctx, uri, arrayOf(I.TITLE, I.BEGIN, I.END, I.EVENT_LOCATION, I.ALL_DAY, I.CALENDAR_DISPLAY_NAME), null, null, "${I.BEGIN} ASC", lim) { c ->
                    JSONObject().put("title", c.getString(0).orEmpty()).put("start_ms", c.getLong(1)).put("end_ms", c.getLong(2)).put("location", c.getString(3).orEmpty())
                        .put("all_day", c.getInt(4) == 1).put("calendar", c.getString(5).orEmpty()) }
                JSONObject().put("from_ms", a).put("to_ms", b).put("count", rows.size).put("events", JSONArray(rows))
            }
            "calendar_add" -> {
                val title = body.optString("title").trim()
                if (title.isEmpty()) return JSONObject().put("error", "缺 title")
                val (s, e) = DataSpec.eventTimes(body.long("start_ms"), body.long("end_ms")).getOrElse { return JSONObject().put("error", it.message) }
                val cal = query(ctx, C.CONTENT_URI, arrayOf(C._ID, C.CALENDAR_DISPLAY_NAME), "${C.CALENDAR_ACCESS_LEVEL}>=500 AND ${C.VISIBLE}=1", null, "${C.IS_PRIMARY} DESC", 1) {
                    it.getLong(0) to it.getString(1).orEmpty() }.firstOrNull() ?: return JSONObject().put("error", "手机上没有可写日历（先在日历 App 登录账号）")
                val v = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, cal.first); put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DTSTART, s); put(CalendarContract.Events.DTEND, e)
                    put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
                    body.optString("location").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                    body.optString("description").takeIf { it.isNotBlank() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
                }
                val id = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)?.lastPathSegment?.toLongOrNull() ?: return JSONObject().put("error", "写入日历失败")
                val min = if (body.has("remind_minutes")) body.optInt("remind_minutes") else 10
                if (min >= 0) ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, id); put(CalendarContract.Reminders.MINUTES, min); put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT) })
                PhoneConsent.of(ctx).audit("data calendar_add $id")
                JSONObject().put("ok", true).put("event_id", id).put("calendar", cal.second).put("start_ms", s).put("end_ms", e)
            }
            "contact_add" -> {
                val name = body.optString("name").trim(); val num = body.optString("number").trim()
                if (name.isEmpty() || DataSpec.digits(num).trimStart('+').length < 3) return JSONObject().put("error", "需要 name 和 number")
                val ops = arrayListOf(
                    ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI).withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build(),
                    ContentProviderOperation.newInsert(D.CONTENT_URI).withValueBackReference(D.RAW_CONTACT_ID, 0)
                        .withValue(D.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build(),
                    ContentProviderOperation.newInsert(D.CONTENT_URI).withValueBackReference(D.RAW_CONTACT_ID, 0)
                        .withValue(D.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, num)
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build())
                ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                PhoneConsent.of(ctx).audit("data contact_add")
                JSONObject().put("ok", true).put("name", name).put("number", num)
            }
            else -> JSONObject().put("error", "不支持：$op")
        }
    }
}
