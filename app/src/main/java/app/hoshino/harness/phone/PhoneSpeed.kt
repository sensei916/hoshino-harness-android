package app.hoshino.harness.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * m2.21 虚拟屏操作提速的纯逻辑（JVM 可测）。
 *
 * - [ShotScale]：发给模型的截图先降采样（长边 ≤ [ShotScale.MAX_LONG]）再 JPEG 72，图片体积约降到 1/4～1/6，
 *   上传与模型读图都更快；文字 UI 树足够时根本不发图（只有模型主动调 phone_screenshot 才截）。
 * - [AppNotesInjector]：每个会话第一次在某个 App 里拿到屏幕（observe / steps）时，自动把这个 App 的已有经验
 *   （m2.20 App 知识库）附在结果里，模型不必先单独调 phone_app_note_get —— 省一次模型往返。
 */
object ShotScale {
    const val MAX_LONG = 1280
    const val QUALITY = 72

    /** 目标尺寸；原图不超过上限时原样。 */
    fun target(w: Int, h: Int, maxLong: Int = MAX_LONG): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return w to h
        val long = maxOf(w, h)
        if (long <= maxLong) return w to h
        val f = maxLong.toDouble() / long
        return maxOf(1, Math.round(w * f).toInt()) to maxOf(1, Math.round(h * f).toInt())
    }
}

class AppNotesInjector(private val maxNotes: Int = MAX_NOTES) {
    private val seen = HashMap<String, MutableSet<String>>()

    /**
     * 会话 [sessionId] 第一次到 [pkg] 时返回要附上的经验（最常用的在前，最多 [maxNotes] 条）；之后同一会话同一 App 不再重复附。
     * [lookup] 按包名找到该 App 的经验（没有返回空）。没有经验也记为已见，避免每步都去读文件。
     */
    @Synchronized
    fun pick(sessionId: String, pkg: String?, lookup: (String) -> Pair<String, List<AppKnowledge.Note>>?): Pair<String, List<AppKnowledge.Note>>? {
        if (pkg.isNullOrBlank()) return null
        val s = seen.getOrPut(sessionId) { HashSet() }
        if (!s.add(pkg)) return null
        val found = runCatching { lookup(pkg) }.getOrNull() ?: return null
        val notes = AppKnowledge.ranked(found.second).take(maxNotes)
        return if (notes.isEmpty()) null else found.first to notes
    }

    @Synchronized fun forget(sessionId: String) { seen.remove(sessionId) }

    companion object {
        const val MAX_NOTES = 6

        fun json(app: String, notes: List<AppKnowledge.Note>): JSONObject = JSONObject()
            .put("app", app)
            .put("notes", JSONArray(notes.map { JSONObject().put("kind", it.kind).put("text", it.text).put("used", it.hits) }))
            .put("hint", "这是该 App 以往自动沉淀的经验（已自动附上，无需再调 phone_app_note_get）：照着做可少走弯路；做完或失败后用 phone_app_note_save 记一条新经验。")
    }
}
