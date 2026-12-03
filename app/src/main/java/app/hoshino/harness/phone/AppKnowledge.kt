package app.hoshino.harness.phone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** m2.20 App 知识库：AI 每次操作完把「怎么做成 / 哪里会失败」按 App 记下来，下次先查再做。纯 JSON 文件，可看可删。 */
object AppKnowledge {
    const val MAX_NOTES = 40
    const val MAX_LEN = 300

    data class Note(val kind: String, val text: String, val ts: Long, val hits: Int)

    fun normKind(k: String) = if (k == "pitfall" || k == "fail") "pitfall" else "howto"

    /** 去重（文本归一后相同则 hits+1、更新时间），超过上限丢最旧且命中最少的。返回新列表。 */
    fun add(notes: List<Note>, kind: String, text: String, now: Long): List<Note> {
        val t = text.trim().replace(Regex("\\s+"), " ").take(MAX_LEN)
        if (t.isEmpty()) return notes
        val k = normKind(kind)
        val key = t.lowercase()
        val i = notes.indexOfFirst { it.kind == k && it.text.lowercase() == key }
        val out = notes.toMutableList()
        if (i >= 0) out[i] = out[i].copy(ts = now, hits = out[i].hits + 1) else out.add(Note(k, t, now, 1))
        while (out.size > MAX_NOTES) {
            val drop = out.minWithOrNull(compareBy<Note>({ it.hits }, { it.ts })) ?: break
            out.remove(drop)
        }
        return out
    }

    /** 常用的排前面：hits 多、时间新。 */
    fun ranked(notes: List<Note>) = notes.sortedWith(compareByDescending<Note> { it.hits }.thenByDescending { it.ts })

    fun forget(notes: List<Note>, match: String): List<Note> =
        if (match.isBlank()) notes else notes.filterNot { it.text.contains(match.trim(), true) }

    fun key(app: String) = AppNameMatch.key(app).ifEmpty { app.trim().lowercase() }

    /** m2.21：按包名找经验——先按 App 名（label），再按包名，再按常用别名（微信/wechat…→ com.tencent.mm）。 */
    fun matchPackage(all: Map<String, Pair<String, List<Note>>>, pkg: String, label: String?): Pair<String, List<Note>>? =
        label?.let { all[key(it)] } ?: all[key(pkg)] ?: all.entries.firstOrNull { AppNameMatch.ALIASES[it.key] == pkg }?.value

    fun forPackage(ctx: Context, pkg: String): Pair<String, List<Note>>? {
        val label = runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
        return withGuide(matchPackage(load(ctx), pkg, label), BuiltinAppGuides.resolve(pkg))
    }

    private fun withGuide(learned: Pair<String, List<Note>>?, guide: BuiltinAppGuides.Guide?): Pair<String, List<Note>>? {
        if (guide == null) return learned
        val builtins = guide.hints.map { Note("howto", it, 0, 0) }
        return (learned?.first ?: guide.name) to (learned?.second.orEmpty() + builtins).distinctBy { it.text }
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "app-knowledge.json")

    fun load(ctx: Context): Map<String, Pair<String, List<Note>>> {
        val f = file(ctx); if (!f.exists()) return emptyMap()
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().associateWith { k ->
            val e = o.getJSONObject(k)
            val a = e.optJSONArray("notes") ?: JSONArray()
            e.optString("app", k) to (0 until a.length()).map { a.getJSONObject(it).let { n -> Note(n.optString("kind"), n.optString("text"), n.optLong("ts"), n.optInt("hits", 1)) } }
        }
    }

    @Synchronized fun save(ctx: Context, all: Map<String, Pair<String, List<Note>>>) {
        val o = JSONObject()
        all.forEach { (k, v) ->
            if (v.second.isNotEmpty()) o.put(k, JSONObject().put("app", v.first).put("notes", JSONArray(v.second.map {
                JSONObject().put("kind", it.kind).put("text", it.text).put("ts", it.ts).put("hits", it.hits) })))
        }
        file(ctx).writeText(o.toString())
    }

    @Synchronized fun handle(ctx: Context, body: JSONObject): JSONObject {
        val op = body.optString("op")
        val app = body.optString("app").trim()
        val all = load(ctx).toMutableMap()
        fun view(a: Pair<String, List<Note>>) = JSONObject().put("app", a.first).put("notes", JSONArray(ranked(a.second).map {
            JSONObject().put("kind", it.kind).put("text", it.text).put("used", it.hits) }))
        return when (op) {
            "app_notes_get" -> if (app.isEmpty()) {
                JSONObject().put("apps", JSONArray(all.values.map { JSONObject().put("app", it.first).put("count", it.second.size) }))
                    .put("builtIn", JSONArray(BuiltinAppGuides.guides.map { it.name }))
            } else {
                val guide = BuiltinAppGuides.resolve(app)
                val learned = all[key(app)] ?: guide?.packages?.firstNotNullOfOrNull { matchPackage(all, it, guide.name) }
                withGuide(learned, guide)?.let { view(it) }
                    ?: JSONObject().put("app", app).put("notes", JSONArray()).put("hint", "还没有这个 App 的经验；做完后用 phone_app_note_save 记一条。")
            }
            "app_notes_save" -> {
                if (app.isEmpty()) return JSONObject().put("error", "需要 app 名称")
                val k = key(app)
                val cur = all[k]?.second ?: emptyList()
                val next = add(cur, body.optString("kind"), body.optString("text"), System.currentTimeMillis())
                all[k] = (all[k]?.first ?: app) to next; save(ctx, all)
                JSONObject().put("ok", true).put("app", app).put("count", next.size)
            }
            "app_notes_forget" -> {
                val k = key(app)
                if (app.isEmpty()) return JSONObject().put("error", "需要 app 名称")
                val cur = all[k]?.second ?: emptyList()
                val next = forget(cur, body.optString("match"))
                if (body.optString("match").isBlank()) all.remove(k) else all[k] = (all[k]?.first ?: app) to next
                save(ctx, all); JSONObject().put("ok", true).put("removed", if (body.optString("match").isBlank()) cur.size else cur.size - next.size)
            }
            else -> JSONObject().put("error", "unknown op")
        }
    }
}
