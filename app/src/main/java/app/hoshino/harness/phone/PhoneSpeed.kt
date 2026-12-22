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
    /**
     * 287: cap long edge at 1024 px (GPT 512×512 vision tile boundary).
     * On 1080×2400 displays: 576×1280 = 6 tiles (1,105 tokens) → 461×1024 = 2 tiles (425 tokens, -61.5% vision tokens)
     * and -36% pixels for faster JPEG encode + upload while keeping UI labels and ref badges crisp.
     */
    const val MAX_LONG = 1024

    /**
     * 288: auxiliary resolution tier when the SAME tool response already carries a rich native accessibility tree
     * (actionable_nodes >= 3, non-OCR, full-frame visual assist). Benefits ALL model families that lack a wire `detail`
     * knob: 1080×2400 → 346×768 cuts Claude vision tokens 629→354 (-43.7%), Gemini 768² tiles 2→1 (516→258, -50.0%),
     * and Qwen-VL/GLM-V 28² patches 629→364 (-42.1%), while sparse/OCR/crop/standalone shots stay at MAX_LONG (1024).
     */
    const val MAX_LONG_AUX = 768
    const val QUALITY = 72

    /** 目标尺寸；原图不超过上限时原样。 */
    fun target(w: Int, h: Int, maxLong: Int = MAX_LONG): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return w to h
        val long = maxOf(w, h)
        if (long <= maxLong) return w to h
        val f = maxLong.toDouble() / long
        return maxOf(1, Math.round(w * f).toInt()) to maxOf(1, Math.round(h * f).toInt())
    }

    /** 按是否已携带丰富原生 UI 树分级缩放：辅助图用 [MAX_LONG_AUX]（768），稀疏屏/OCR/局部裁剪/纯截屏保留 [MAX_LONG]（1024）。 */
    fun targetFor(w: Int, h: Int, richTree: Boolean): Pair<Int, Int> =
        target(w, h, if (richTree) MAX_LONG_AUX else MAX_LONG)

    /** OpenAI high-detail vision 512×512 tile count after standard 2048/768-short-side scaling. */
    fun gptVisionTiles(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return 0
        var sw = w.toDouble(); var sh = h.toDouble()
        val maxSide = maxOf(sw, sh)
        if (maxSide > 2048.0) { val s = 2048.0 / maxSide; sw *= s; sh *= s }
        val minSide = minOf(sw, sh)
        if (minSide > 768.0) { val s = 768.0 / minSide; sw *= s; sh *= s }
        return kotlin.math.ceil(sw / 512.0).toInt() * kotlin.math.ceil(sh / 512.0).toInt()
    }

    /** Anthropic Claude vision token estimate: ceil((w * h) / 750) after 1568 long-edge cap. */
    fun claudeVisionTokens(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return 0
        val (sw, sh) = target(w, h, 1568)
        return kotlin.math.ceil((sw.toDouble() * sh.toDouble()) / 750.0).toInt()
    }

    /** Gemini 2.5+ vision 768×768 tile count (258 tokens/tile; <=384×384 is 1 tile). */
    fun geminiVisionTiles(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return 0
        if (w <= 384 && h <= 384) return 1
        return kotlin.math.ceil(w / 768.0).toInt() * kotlin.math.ceil(h / 768.0).toInt()
    }

    /** Qwen-VL / GLM-V 28×28 visual patch count estimate. */
    fun qwenVisionPatches(w: Int, h: Int): Int {
        if (w <= 0 || h <= 0) return 0
        return kotlin.math.ceil(w / 28.0).toInt() * kotlin.math.ceil(h / 28.0).toInt()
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
