package app.hoshino.harness.workbench

import android.content.Context
import android.util.AtomicFile
import app.hoshino.harness.core.DeviceEncryptedFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class PreferenceNote(val key: String, val description: String)
internal data class Tracker(val id: String, val title: String, val unit: String, val target: Double?)
internal data class TrackerEntry(val id: String, val value: Double, val note: String, val at: Long)

/** The same private store backs the native screens and the authenticated kernel tools. */
internal class LocalWorkbench(
    directory: File, private val clock: () -> Long = System::currentTimeMillis, encryptAtRest: Boolean = false,
) {
    private val path = File(directory, "local-workbench.json")
    private val storage = AtomicFile(path)
    private val protected = if (encryptAtRest) DeviceEncryptedFile(path, "hoshino.local.workbench") else null
    private val state by lazy {
        val data = if (protected != null) protected.read { JSONObject(it.decodeToString()) }
            else try { storage.readFully() } catch (_: java.io.FileNotFoundException) { null }
        data?.let { JSONObject(it.decodeToString()) } ?: JSONObject()
    }
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    @Synchronized fun capsuleData(): JSONObject = JSONObject(state.toString())

    @Synchronized fun restoreCapsule(data: JSONObject) = update {
        for (key in keys().asSequence().toList()) remove(key)
        for (key in data.keys()) put(key, data.get(key))
    }

    @Synchronized fun preferencesEnabled(): Boolean = state.optBoolean("remember")

    @Synchronized fun enablePreferences(enabled: Boolean) = update {
        put("remember", enabled)
    }

    @Synchronized fun preferences(): List<PreferenceNote> {
        val notes = state.optJSONObject("preferences") ?: return emptyList()
        return notes.keys().asSequence().sorted().map { PreferenceNote(it, notes.getString(it)) }.toList()
    }

    @Synchronized fun remember(key: String, description: String) {
        val name = key.trim()
        val detail = description.trim()
        require(name.length in 1..48 && localText(name) && '\n' !in name) { "请填写简短的偏好名称" }
        require(detail.length in 1..300 && localText(detail)) { "请输入 1 至 300 个字符" }
        val notes = state.optJSONObject("preferences")
        require(notes == null || notes.has(name) || notes.length() < 50) { "偏好已到 50 条，请先整理旧记录" }
        update { objectAt("preferences").put(name, detail) }
    }

    @Synchronized fun forget(key: String) = update {
        optJSONObject("preferences")?.remove(key)
    }

    @Synchronized fun forgetAll() = update {
        remove("preferences")
    }

    @Synchronized fun agentPreferences(): List<PreferenceNote> =
        if (preferencesEnabled()) preferences() else emptyList()

    @Synchronized fun trackers(): List<Tracker> = state.optJSONArray("trackers").objects().map { o ->
        Tracker(o.getString("id"), o.getString("title"), o.getString("unit"), o.optDouble("target").takeIf(Double::isFinite))
    }

    @Synchronized fun createTracker(title: String, unit: String, target: Double?): Tracker {
        val name = title.trim()
        val measure = unit.trim()
        require(name.length in 1..64 && localText(name) && '\n' !in name) { "请输入 1 至 64 个字符的名称" }
        require(measure.length in 1..16 && localText(measure) && '\n' !in measure) { "请输入 1 至 16 个字符的单位" }
        require(target == null || target.isFinite() && target > 0 && target <= MAX_VALUE) { "目标须为正数" }
        require(trackers().size < 30) { "工作台已固定 30 个记录器" }
        val tracker = Tracker(UUID.randomUUID().toString(), name, measure, target)
        update { arrayAt("trackers").put(JSONObject().put("id", tracker.id).put("title", name).put("unit", measure).put("target", target ?: JSONObject.NULL)) }
        return tracker
    }

    @Synchronized fun removeTracker(id: String) = update {
        put("trackers", JSONArray(optJSONArray("trackers").objects().filter { it.optString("id") != id }))
        optJSONObject("entries")?.remove(id)
    }

    @Synchronized fun entries(id: String): List<TrackerEntry> = state.optJSONObject("entries")?.optJSONArray(id).objects().map {
        TrackerEntry(it.getString("id"), it.getDouble("value"), it.getString("note"), it.getLong("at"))
    }

    @Synchronized fun log(id: String, value: Double, note: String): TrackerEntry {
        require(trackers().any { it.id == id }) { "这个记录器已删除" }
        require(value.isFinite() && value > 0 && value <= MAX_VALUE) { "记录值须为正数" }
        val detail = note.trim()
        require(detail.length <= 120 && localText(detail)) { "备注最多 120 个字符" }
        require(entries(id).size < 1_000) { "已保存 1,000 条记录，请先删除旧记录" }
        val entry = TrackerEntry(UUID.randomUUID().toString(), value, detail, clock())
        update {
            objectAt("entries").arrayAt(id).put(JSONObject().put("id", entry.id).put("value", value).put("note", detail).put("at", entry.at))
        }
        return entry
    }

    @Synchronized fun removeEntry(trackerId: String, entryId: String) = update {
        optJSONObject("entries")?.let { root ->
            root.put(trackerId, JSONArray(root.optJSONArray(trackerId).objects().filter { it.optString("id") != entryId }))
        }
    }

    @Synchronized fun call(tool: String, args: JSONObject): JSONObject = when (tool) {
        "preference_list" -> JSONObject().put("enabled", preferencesEnabled()).put("notes", JSONArray(agentPreferences().map {
            JSONObject().put("name", it.key).put("description", it.description)
        }))
        "preference_save" -> {
            check(preferencesEnabled()) { "请先在设置的「偏好记忆」中允许对话使用偏好" }
            remember(args.getString("name"), args.getString("description"))
            JSONObject().put("saved", true)
        }
        "tracker_list" -> JSONObject().put("trackers", JSONArray(trackers().map {
            JSONObject().put("id", it.id).put("title", it.title).put("unit", it.unit).put("target", it.target ?: JSONObject.NULL)
        }))
        "tracker_create" -> {
            val target = if (args.isNull("target")) null else args.getDouble("target")
            val tracker = createTracker(args.getString("title"), args.getString("unit"), target)
            JSONObject().put("id", tracker.id).put("title", tracker.title)
        }
        "tracker_record" -> {
            val entry = log(args.getString("id"), args.getDouble("value"), args.optString("note"))
            JSONObject().put("saved", true).put("id", entry.id)
        }
        "tracker_read" -> {
            val id = args.getString("id")
            require(trackers().any { it.id == id }) { "这个记录器已删除" }
            val zone = ZoneId.systemDefault()
            val now = workbenchLocalDate(clock(), zone)
            val recent = entries(id)
            JSONObject().put("days", JSONArray(trackerDays(recent, now, zone).map { (day, total) ->
                JSONObject().put("day", day.toString()).put("total", total)
            })).put("recent", JSONArray(recent.takeLast(20).reversed().map {
                JSONObject().put("value", it.value).put("at", it.at).put("note", it.note)
            }))
        }
        else -> error("未找到这个工作台操作")
    }

    private fun update(edit: JSONObject.() -> Unit) {
        val draft = JSONObject(state.toString()).apply(edit)
        if (draft.toString() == state.toString()) return
        val bytes = draft.toString().toByteArray(Charsets.UTF_8)
        if (protected != null) protected.write(bytes)
        else {
            val stream = storage.startWrite()
            try {
                stream.write(bytes)
                storage.finishWrite(stream)
            } catch (failure: Exception) {
                storage.failWrite(stream)
                throw failure
            }
        }
        for (key in state.keys().asSequence().toList()) state.remove(key)
        for (key in draft.keys()) state.put(key, draft.get(key))
        changes.value++
    }

    companion object {
        const val MAX_VALUE = 1_000_000_000.0
        @Volatile private var instance: LocalWorkbench? = null
        fun of(context: Context): LocalWorkbench = instance ?: synchronized(this) {
            instance ?: LocalWorkbench(context.applicationContext.filesDir, encryptAtRest = true).also { instance = it }
        }
    }
}

// Instant.atZone and ZonedDateTime.toLocalDate are available on Android 10.
internal fun workbenchLocalDate(epochMillis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

internal fun trackerDays(entries: List<TrackerEntry>, today: LocalDate, zone: ZoneId): Map<LocalDate, Double> {
    val sums = entries.groupingBy { workbenchLocalDate(it.at, zone) }
        .fold(0.0) { total, entry -> total + entry.value }
    return (6L downTo 0L).associate { ago -> today.minusDays(ago).let { it to (sums[it] ?: 0.0) } }
}

private fun localText(text: String) = text.none { it.isISOControl() && it != '\n' }
internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

internal fun JSONObject.objectAt(key: String): JSONObject =
    optJSONObject(key) ?: JSONObject().also { put(key, it) }

internal fun JSONObject.arrayAt(key: String): JSONArray =
    optJSONArray(key) ?: JSONArray().also { put(key, it) }
