package app.hoshino.harness.core

import org.json.JSONObject

// The embedded dsh SessionEventMap v0.2.2 declares both boundaries as
// {turn:number}; the turn/end also requires a TurnEndReason. JS writes integer tokens.
internal fun squadTurnNumber(data: JSONObject?): Long? = when (val raw = data?.opt("turn")) {
    is Int -> raw.toLong()
    is Long -> raw
    else -> null
}?.takeIf { it >= 0L }

internal fun squadEndKind(data: JSONObject?): String? =
    (data?.optJSONObject("reason")?.opt("kind") as? String)?.takeIf { it.isNotBlank() }

/** One per squad member session; socket frames and reconnect snapshots use the same fence. */
internal class SquadTurnBoundary {
    private var lastBoundary = -1
    private var open: Long? = null
    private var openSeq = -1

    fun start(seq: Int, data: JSONObject): Boolean {
        val n = squadTurnNumber(data) ?: return false
        if (seq <= lastBoundary || n == open) return false
        open = n; openSeq = seq; lastBoundary = seq
        return true
    }

    fun end(seq: Int, data: JSONObject): String? {
        val n = squadTurnNumber(data) ?: return null
        if (n != open || seq <= lastBoundary || squadEndKind(data) == null) return null
        val id = "e:$openSeq"
        open = null; lastBoundary = seq
        return id
    }
}

/** Only the exact observed turn's durable end can close a missing WebSocket event. */
internal data class SquadTurnReceipt(val text: String, val cancelled: Boolean, val failure: String?)

internal fun recoverSquadTurn(records: List<JSONObject>, startId: String): SquadTurnReceipt? {
    val startSeq = startId.takeIf { it.startsWith("e:") }?.substring(2)?.toIntOrNull() ?: return null
    val startIndex = records.indexOfFirst { it.optInt("seq", -1) == startSeq && it.optString("type") == "turn/start" }
    if (startIndex < 0) return null
    fun turn(e: JSONObject) = squadTurnNumber(e.optJSONObject("data"))
    val identity = turn(records[startIndex]) ?: return null
    val body = StringBuilder()
    for (index in startIndex + 1 until records.size) {
        val e = records[index]
        if (e.optInt("seq", -1) <= startSeq) return null
        val data = e.optJSONObject("data") ?: continue
        when (e.optString("type")) {
            "turn/start" -> return null
            "turn/end" -> {
                if (turn(e) != identity) return null
                val reason = data.optJSONObject("reason") ?: return null
                val kind = squadEndKind(data) ?: return null
                return SquadTurnReceipt(body.toString(), kind == "aborted", squadTurnFailure(kind, reason.optJSONObject("error")))
            }
            "assistant/message" -> {
                if (data.has("turn") && turn(e) != identity) return null
                val blocks = data.optJSONObject("message")?.optJSONArray("content") ?: continue
                val part = buildString {
                    for (i in 0 until blocks.length()) {
                        if (length >= 28000) break
                        val b = blocks.optJSONObject(i) ?: continue
                        if (b.optString("type") == "text") append(b.optString("text").take(28000 - length))
                    }
                }
                if (part.isNotEmpty() && body.length < 28000) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(part.take(28000 - body.length))
                }
            }
        }
    }
    return null
}
