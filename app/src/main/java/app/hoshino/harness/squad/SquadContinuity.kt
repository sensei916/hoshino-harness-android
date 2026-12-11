package app.hoshino.harness.squad

import org.json.JSONArray
import org.json.JSONObject

/** Build a small, room-scoped handoff from confirmed public messages, not member sessions.
 * A vigorous five-person discussion must not push its own user question out of context. */
internal object SquadContinuity {
    private const val HISTORY_ROWS = 8
    private const val HISTORY_CHARS = 320

    fun history(room: SquadRoom): List<JSONObject> {
        val eligible = room.lines.indices.filter {
            val l = room.lines[it]
            !l.note && !l.interrupted && (l.body.isNotBlank() || l.files.isNotEmpty())
        }
        val chosen = linkedSetOf<Int>()
        // Keep the user anchors AND the latest position of each active voice, then spend
        // the remainder on the newest public dialogue. Return it in original transcript order.
        chosen += eligible.filter { room.lines[it].member == null }.takeLast(2)
        room.members.forEach { member ->
            eligible.lastOrNull { room.lines[it].member == member.seat.id }?.let { chosen += it }
        }
        for (index in eligible.asReversed()) {
            if (chosen.size >= HISTORY_ROWS) break
            chosen += index
        }
        return chosen.sorted().map { index ->
            val l = room.lines[index]
            val name = if (l.member == null) "用户" else
                room.members.firstOrNull { it.seat.id == l.member }?.seat?.name ?: "原群成员"
            JSONObject().put("发言者", name).put("公开内容节选", excerpt(l.body,HISTORY_CHARS)).apply {
                // Names are visible to this group, but filenames alone confer no access
                // to previous bytes/URIs and are not evidence that anyone read the file.
                if (l.files.isNotEmpty()) put("上次附件（仅文件名）",
                    JSONArray(l.files.take(3).map { excerpt(it.name,96) }))
            }
        }
    }

    /** Only the people taking part now and their public roles. Never expose providers,
     * private member briefs, member session IDs or attachments from another room. */
    fun roster(plan: RunPlan, current: Map<String, Seat> = emptyMap()): JSONArray = JSONArray(plan.rounds.groupBy { it.seat.id }.map { (id, rounds) ->
        val seat = current[id] ?: rounds.first().seat
        JSONObject().put("成员",seat.name).put("职责",excerpt(seat.role,120))
            .put("本轮环节",JSONArray(rounds.map { it.phase.handoffLabel() }.distinct()))
    })

    fun excerpt(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val gap = "\n[中间省略]\n"
        val keep = limit - gap.length
        var left = keep * 2 / 3
        var right = text.length - (keep - left)
        if (left > 0 && text[left-1].isHighSurrogate()) left--
        if (right < text.length && text[right].isLowSurrogate()) right++
        return text.substring(0,left) + gap + text.substring(right)
    }
}
