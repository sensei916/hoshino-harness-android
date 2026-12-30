package app.hoshino.harness.phone

/** Why a [ScreenReader] loop stopped. */
object ReadStop {
    const val FOUND = "found"
    const val END = "end"
    const val MAX_SCROLLS = "max_scrolls"
    const val MAX_ITEMS = "max_items"
    const val MAX_CHARS = "max_chars"
    const val NEEDS_USER = "needs_user"
    const val SECURE = "secure"
    const val APP_CHANGED = "app_changed"
    const val SCROLL_FAILED = "scroll_failed"
    const val STOPPED = "stopped"
}

data class FindResult(val matches: List<QueryMatch>, val total: Int, val scrolls: Int, val stop: String, val detail: String?, val screen: ScreenSnapshot)

data class CollectResult(
    val rows: List<ListRow>,
    val keys: List<String>,
    val screens: Int,
    val scrolls: Int,
    val stop: String,
    val detail: String?,
    /** Screens merged without overlap evidence (normal after an exact page scroll; not reported to the model). */
    val unaligned: Int,
    val cursor: ReadCursor?,
    /** A cursor was given but none of its rows is on the screen any more: reading restarted from the current screen. */
    val cursorLost: Boolean,
    val screen: ScreenSnapshot,
)

/**
 * The scrolling loops behind phone_find and phone_collect. Scrolls go through [PhonePort.perform] (so the controller's
 * guards — locked screen, Hoshino's own screens — apply to every one), then wait for the list to settle.
 */
class ScreenReader(private val port: PhonePort, private val stopRequested: () -> String? = { null }) {

    private suspend fun scroll(s: ScreenSnapshot, direction: String, fromY: Int, toY: Int): String? {
        val list = ScreenQueries.listIn(s, fromY, toY)
        val out = port.perform(PhoneStep(StepKind.scroll, ref = list?.ref?.ifEmpty { null }, direction = direction), list)
        if (!out.ok) return out.detail ?: "scroll failed"
        port.waitQuiet(QUIET_MS, SETTLE_MS)
        return null
    }

    private fun blocked(s: ScreenSnapshot, app: String?): Pair<String, String?>? = when {
        stopRequested() != null -> ReadStop.STOPPED to stopRequested()
        s.secure -> ReadStop.SECURE to "secure screen: use phone_handoff"
        SystemScreens.needsUser(s) != null -> ReadStop.NEEDS_USER to SystemScreens.needsUser(s)?.reason
        app != null && s.packageName != app -> ReadStop.APP_CHANGED to s.packageName
        else -> null
    }

    suspend fun find(p: FindParams): FindResult {
        var s = port.read()
        val app = s.packageName
        var scrolls = 0
        while (true) {
            blocked(s, app)?.let { (stop, why) -> return FindResult(emptyList(), 0, scrolls, stop, why, s) }
            val (ms, total) = ScreenQueries.query(s, p.query)
            if (ms.isNotEmpty()) return FindResult(ms, total, scrolls, ReadStop.FOUND, null, s)
            if (scrolls >= p.maxScrolls) return FindResult(emptyList(), 0, scrolls, ReadStop.MAX_SCROLLS, null, s)
            scroll(s, p.direction, 0, 999)?.let { return FindResult(emptyList(), 0, scrolls, ReadStop.SCROLL_FAILED, it, s) }
            scrolls++
            val next = port.read()
            if (unchanged(s, next)) return FindResult(emptyList(), 0, scrolls, ReadStop.END, "content stopped moving", next)
            s = next
        }
    }

    suspend fun collect(p: CollectParams): CollectResult {
        var s = port.read()
        val app = s.packageName
        var acc = emptyList<ListRow>()
        var screens = 0; var scrolls = 0; var gaps = 0; var stall = 0
        var cursorLost = false
        var seen = 0
        var stop = ReadStop.END; var detail: String? = null
        while (true) {
            val b = blocked(s, app)
            if (b != null) { stop = b.first; detail = b.second; break }
            val page = ScreenQueries.rows(s, p.fromY, p.toY)
            screens++
            val added: Int
            if (screens == 1 && p.cursor != null) {
                // Continue after the cursor's rows; when none of them is on screen any more, start over from what is visible.
                val found = ScreenQueries.resume(p.cursor, page)
                if (found == null) cursorLost = true
                acc = found?.first ?: page
                seen = found?.second ?: 0
                added = acc.size - seen
            } else {
                val m = ScreenQueries.merge(p.direction, acc, page)
                if (m.gap) gaps++
                acc = m.rows
                added = m.added
            }
            stall = if (screens > 1 && added == 0) stall + 1 else 0
            if (acc.size - seen >= p.maxItems) { stop = ReadStop.MAX_ITEMS; break }
            if (acc.sumOf { it.text.length + ROW_OVERHEAD } >= ScreenQueries.MAX_CHARS) { stop = ReadStop.MAX_CHARS; break }
            if (stall >= 2) { stop = ReadStop.END; detail = "no new rows"; break }
            if (scrolls >= p.maxScrolls) { stop = ReadStop.MAX_SCROLLS; break }
            val failed = scroll(s, p.direction, p.fromY, p.toY)
            if (failed != null) { stop = ReadStop.SCROLL_FAILED; detail = failed; break }
            scrolls++
            val next = port.read()
            if (unchanged(s, next)) { s = next; stop = ReadStop.END; detail = "content stopped moving"; break }
            s = next
        }
        // Rows of the cursor itself were returned by the previous call.
        var rows = if (p.direction == "up") acc.dropLast(seen) else acc.drop(seen)
        // Up: the newest returned rows are at the start of the list; the cut keeps the ones nearest the starting point.
        var cut = false
        if (rows.size > p.maxItems) { rows = if (p.direction == "up") rows.takeLast(p.maxItems) else rows.take(p.maxItems); cut = true }
        var chars = 0
        val within = if (p.direction == "up") rows.asReversed().takeWhile { r -> chars += r.text.length + ROW_OVERHEAD; chars <= ScreenQueries.MAX_CHARS }.asReversed()
            else rows.takeWhile { r -> chars += r.text.length + ROW_OVERHEAD; chars <= ScreenQueries.MAX_CHARS }
        if (within.size < rows.size) { rows = within; cut = true; stop = ReadStop.MAX_CHARS }
        val more = stop != ReadStop.END && stop != ReadStop.NEEDS_USER && stop != ReadStop.SECURE && stop != ReadStop.APP_CHANGED
        val cursor = if ((more || cut) && rows.isNotEmpty()) ScreenQueries.cursorFor(p.direction, rows) else null
        return CollectResult(rows, ScreenQueries.displayKeys(rows), screens, scrolls, stop, detail, gaps, cursor, cursorLost, s)
    }

    private fun unchanged(a: ScreenSnapshot, b: ScreenSnapshot): Boolean =
        if (a.hash != 0L && b.hash != 0L) a.hash == b.hash
        else a.elements.map { it.name to it.bounds } == b.elements.map { it.name to it.bounds }

    companion object {
        const val QUIET_MS = 300L
        const val SETTLE_MS = 1_500L
        /** Characters a row costs in the output besides its text (key, separator, newline). */
        const val ROW_OVERHEAD = 10
    }
}
