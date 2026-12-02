package app.hoshino.harness.ui.extensions

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

// ================================================================ m2.29 插件市场：界面数据模型与解析（纯逻辑，可单测）

@Immutable
data class MarketSource(val url: String, val title: String, val count: Int?, val error: String?, val builtin: Boolean = false, val fetchedAt: Long? = null)

@Immutable
data class MarketCard(
    val name: String, val title: String, val description: String, val icon: String, val author: String,
    val category: String, val recommended: String?, val compatible: Boolean, val status: String, val installedVersion: String?,
    val latest: String? = recommended, val requires: String? = null, val published: Long = 0, val web: Boolean = false,
) {
    val version: String? get() = recommended ?: latest
    val canInstall: Boolean get() = status == "available" || status == "update"
}

@Immutable
data class MarketOption(val id: String, val title: String, val count: Int = 0)

@Immutable
data class MarketPage(
    val title: String, val total: Int, val hiddenWeb: Int, val categories: List<MarketOption>,
    val cards: List<MarketCard>, val error: String?, val stale: Boolean = false, val fetchedAt: Long? = null,
)

@Immutable
/** [loose]：只在「同一补丁号的 DSH 预发布线视为同一版本」时才兼容（如内核 0.2.2-alpha.2 对 `>=0.2.2-rc.1`），可直接装，界面给一句说明。 */
data class MarketVersion(val version: String, val published: Long, val prerelease: Boolean, val compatible: Boolean?, val engines: String?, val source: String, val loose: Boolean = false)

@Immutable
data class MarketDetail(
    val card: MarketCard, val homepage: String, val repository: String, val keywords: List<String>,
    val versions: List<MarketVersion>, val sourceTitle: String, val sourceUrl: String, val categoryTitle: String = "",
)

@Immutable
data class InstalledPlugin(
    val name: String, val id: String, val title: String, val description: String, val icon: String, val author: String,
    val version: String?, val latest: String?, val update: Boolean, val source: String?, val installedAt: Long?,
)

/** 排序：热门（索引的推荐/星数/下载量，没有就保持索引精选顺序）、最新发布、名称。 */
enum class MarketSort(val id: String, val label: String) { Popular("popular", "热门"), Latest("latest", "最新"), Name("name", "名称") }

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
internal fun JSONObject.str(key: String): String = if (!has(key) || isNull(key)) "" else optString(key)
private fun JSONObject.longOrNull(key: String): Long? = if (!has(key) || isNull(key)) null else optLong(key)

object MarketParse {
    fun sources(o: JSONObject) = o.optJSONArray("sources").objects().map {
        MarketSource(it.getString("url"), it.str("title").ifBlank { it.getString("url") }, if (it.isNull("count") || !it.has("count")) null else it.optInt("count"),
            it.str("error").ifBlank { null }, it.optBoolean("builtin"), it.longOrNull("fetchedAt"))
    }

    fun card(o: JSONObject) = MarketCard(
        o.getString("name"), o.str("title").ifBlank { o.getString("name") }, o.str("description").trim(), o.str("icon"), o.str("author"),
        o.str("category"), o.str("recommended").ifBlank { null }, o.optBoolean("compatible", true), o.str("status").ifBlank { "available" }, o.str("installedVersion").ifBlank { null },
        o.str("latest").ifBlank { null } ?: o.str("recommended").ifBlank { null }, o.str("requires").ifBlank { null }, o.optLong("published"), o.optBoolean("web"),
    )

    fun page(o: JSONObject) = MarketPage(
        o.str("title"), o.optInt("total"), o.optInt("hiddenWeb"),
        o.optJSONArray("categories").objects().map { MarketOption(it.getString("id"), it.str("title").ifBlank { it.getString("id") }, it.optInt("count")) },
        o.optJSONArray("plugins").objects().map(::card), o.str("error").ifBlank { null }, o.optBoolean("stale"), o.longOrNull("fetchedAt"),
    )

    fun detail(o: JSONObject) = MarketDetail(
        card(o), o.str("homepage"), o.str("repository"), (0 until (o.optJSONArray("keywords")?.length() ?: 0)).map { o.getJSONArray("keywords").getString(it) },
        o.optJSONArray("versions").objects().map {
            MarketVersion(it.getString("version"), it.optLong("published"), it.optBoolean("prerelease"), if (it.isNull("compatible") || !it.has("compatible")) null else it.optBoolean("compatible"), it.str("engines").ifBlank { null }, it.str("source"), it.optBoolean("loose"))
        },
        o.str("sourceTitle"), o.str("sourceUrl"), o.str("categoryTitle"),
    )

    fun installed(o: JSONObject) = o.optJSONArray("plugins").objects().map {
        InstalledPlugin(it.getString("name"), it.str("id"), it.str("title").ifBlank { it.getString("name") }, it.str("description"), it.str("icon"), it.str("author"),
            it.str("version").ifBlank { null }, it.str("latest").ifBlank { null }, it.optBoolean("update"), it.str("source").ifBlank { null }, it.longOrNull("installedAt"))
    }
}

object MarketText {
    /** "3 天前" / "2026-08-23"。published 为秒（索引 publishTimestamp）。 */
    fun ago(publishedSeconds: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (publishedSeconds <= 0) return ""
        val days = (nowMs / 1000 - publishedSeconds) / 86400
        return when {
            days < 1 -> "今天"
            days < 30 -> "$days 天前"
            days < 365 -> "${days / 30} 个月前"
            else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date(publishedSeconds * 1000))
        }
    }

    fun bytes(n: Long): String = when {
        n >= 1024 * 1024 -> "%.1f MB".format(n / 1048576.0)
        n >= 1024 -> "${n / 1024} KB"
        else -> "$n B"
    }

    /** 错误文案首行做标题，其余（逐源记录）做详情。 */
    fun splitError(message: String?): Pair<String, String?> {
        val m = message?.trim().orEmpty().ifEmpty { "未知错误" }
        val first = m.lineSequence().first()
        val rest = m.lineSequence().drop(1).joinToString("\n").trim().ifEmpty { null }
        return first to rest
    }

    /** 名称的首字（中文取第一个字，英文取首字母大写；去掉 dsh- 前缀）。 */
    fun monogram(title: String): String {
        val t = title.trim().substringAfterLast('/').removePrefix("dsh-").removePrefix("DSH ").trim()
        val ch = t.firstOrNull { it.isLetterOrDigit() } ?: return "?"
        return ch.uppercase()
    }
}
