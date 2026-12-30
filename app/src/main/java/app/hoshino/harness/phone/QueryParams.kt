package app.hoshino.harness.phone

import org.json.JSONObject

/**
 * WP-4 (B-1) composite reads: query / extract / find / collect.
 *
 * Everything that decides what a screen *says* is a pure function here ([ScreenQueries]) so it is unit-tested on the JVM;
 * the loops that scroll ([ScreenReader]) only drive a [PhonePort], so long lists and chat histories are read to the end
 * on the phone and come back to the model as one structured result instead of one round-trip per screen.
 *
 * Beyond Mika's phone_collect (which merges plain text lines): rows are grouped structurally (list item containers first,
 * then vertical bands), every row carries a stable key, overlapping screens are aligned by key sequence (two identical
 * messages that are really two messages both survive), rows cut off at the list edge are matched against their full copy,
 * and a `cursor` lets the next call continue where this one stopped.
 */
data class ElementQuery(val text: String? = null, val id: String? = null, val role: String? = null, val inside: String? = null, val limit: Int = DEFAULT_LIMIT) {
    val empty: Boolean get() = text == null && id == null && role == null && inside == null

    companion object {
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 60
        fun parse(o: JSONObject): ElementQuery {
            fun str(k: String) = o.optString(k).trim().takeIf { o.has(k) && !o.isNull(k) && it.isNotEmpty() }?.take(200)
            val q = ElementQuery(str("text"), str("id"), str("role"), str("inside"), ScreenQueries.int(o, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT))
            require(!q.empty) { "give at least one of text, id, role, inside" }
            return q
        }
    }
}

enum class ExtractMode { text, rows, form }

data class ExtractParams(val mode: ExtractMode, val fromY: Int, val toY: Int) {
    companion object {
        fun parse(o: JSONObject): ExtractParams {
            val m = o.optString("mode").ifBlank { "text" }
            val mode = runCatching { ExtractMode.valueOf(m) }.getOrElse { throw IllegalArgumentException("mode must be text, rows or form") }
            val (from, to) = ScreenQueries.band(o)
            return ExtractParams(mode, from, to)
        }
    }
}

data class FindParams(val query: ElementQuery, val direction: String, val maxScrolls: Int) {
    companion object {
        const val DEFAULT_SCROLLS = 10
        const val MAX_SCROLLS = 30
        fun parse(o: JSONObject): FindParams =
            FindParams(ElementQuery.parse(o), ScreenQueries.direction(o, setOf("up", "down", "left", "right")), ScreenQueries.int(o, "max_scrolls", DEFAULT_SCROLLS, 0, MAX_SCROLLS))
    }
}

data class CollectParams(val direction: String, val fromY: Int, val toY: Int, val maxItems: Int, val maxScrolls: Int, val cursor: ReadCursor?) {
    companion object {
        const val DEFAULT_ITEMS = 80
        const val MAX_ITEMS = 300
        const val DEFAULT_SCROLLS = 15
        const val MAX_SCROLLS = 40
        fun parse(o: JSONObject): CollectParams {
            val direction = ScreenQueries.direction(o, setOf("up", "down"))
            val (from, to) = ScreenQueries.band(o)
            val cursor = o.optString("cursor").takeIf { o.has("cursor") && !o.isNull("cursor") && it.isNotBlank() }?.let {
                ReadCursor.parse(it) ?: throw IllegalArgumentException("bad cursor")
            }
            require(cursor == null || cursor.direction == direction) { "cursor was made for direction ${cursor?.direction}" }
            return CollectParams(direction, from, to, ScreenQueries.int(o, "max_items", DEFAULT_ITEMS, 1, MAX_ITEMS), ScreenQueries.int(o, "max_scrolls", DEFAULT_SCROLLS, 0, MAX_SCROLLS), cursor)
        }
    }
}

/** Where a collect stopped: direction plus the keys of the last rows it returned (in reading order). */
data class ReadCursor(val direction: String, val keys: List<String>) {
    fun encode(): String = "c1." + direction + "." + keys.joinToString(".")

    companion object {
        const val KEYS = 4
        private val KEY = Regex("[0-9a-f]{8}")
        fun parse(s: String): ReadCursor? {
            val parts = s.trim().split('.')
            if (parts.size < 3 || parts[0] != "c1" || parts[1] !in setOf("up", "down")) return null
            val keys = parts.drop(2)
            if (keys.size > KEYS || keys.any { !KEY.matches(it) }) return null
            return ReadCursor(parts[1], keys)
        }
    }
}

/**
 * One list row. [key] is a short hash of the normalised text (the same row has the same key on every screen);
 * [ref] is the element to act on while it is on screen; [clipTop]/[clipBottom] = cut off by (or touching) that list edge.
 */
data class ListRow(val key: String, val text: String, val top: Int, val bottom: Int, val ref: String?, val clipTop: Boolean = false, val clipBottom: Boolean = false) {
    val clipped: Boolean get() = clipTop || clipBottom
}

data class MergeResult(val rows: List<ListRow>, val added: Int, val gap: Boolean)

data class QueryMatch(val element: UiElement, val path: List<String>, val row: String?)
