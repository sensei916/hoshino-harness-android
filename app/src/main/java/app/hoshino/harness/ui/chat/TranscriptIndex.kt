package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.TailSnapshot
import java.util.RandomAccess

/**
 * Scroll surface for a conversation. History rows and their user-message offsets are indexed
 * once per history snapshot; a token only replaces the small current-turn window at the top of a
 * reverse LazyColumn. Old frames stay readable even when Compose is laying out a newer frame.
 */
internal class TranscriptIndex {
    private var prefix: List<TurnPresentation>? = null
    private var indexed = History(emptyList(), IntArray(0))
    internal var historyRowsIndexed = 0L; private set

    class History(val reversed: List<ChatRow>, val userOffsets: IntArray)

    fun frame(turns: List<TurnPresentation>): Frame {
        val history = (turns as? TailSnapshot)?.prefix ?: if (turns.isEmpty()) emptyList() else turns.dropLast(1)
        if (history !== prefix) {
            val reversed = ArrayList<ChatRow>()
            val offsets = ArrayList<Int>()
            for (ti in history.indices.reversed()) {
                val rows = history[ti].rows
                for (ri in rows.indices.reversed()) {
                    val row = rows[ri]
                    if (row is ChatRow.UserRow) offsets.add(reversed.size)
                    reversed.add(row)
                }
            }
            historyRowsIndexed += reversed.size
            indexed = History(reversed, offsets.toIntArray())
            prefix = history
        }
        return Frame(indexed, turns.lastOrNull()?.rows.orEmpty())
    }

    class Frame internal constructor(private val history: History, private val current: List<ChatRow>) {
        val rows: List<ChatRow> = object : AbstractList<ChatRow>(), RandomAccess {
            override val size get() = current.size + history.reversed.size
            override fun get(index: Int): ChatRow = if (index < current.size) current[current.lastIndex - index]
                else history.reversed[index - current.size]
        }

        // The presenter puts the (optional) user row first in chronological order, last in reverse.
        private val currentUser = if (current.firstOrNull() is ChatRow.UserRow) 1 else 0

        fun jumps(capacity: Int): List<TurnJump> {
            val count = history.userOffsets.size + currentUser
            val n = minOf(count, capacity, MAX_TURN_JUMPS)
            if (n < 3) return emptyList()
            return List(n) { chronological ->
                val offset = ((n - 1 - chronological).toLong() * (count - 1) / (n - 1)).toInt()
                val position = if (offset < currentUser) current.lastIndex
                    else current.size + history.userOffsets[offset - currentUser]
                TurnJump(position + 1, count - offset) // bottom spacer at LazyColumn index zero
            }
        }
    }
}
