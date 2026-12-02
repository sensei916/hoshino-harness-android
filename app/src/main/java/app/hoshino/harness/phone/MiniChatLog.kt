package app.hoshino.harness.phone

import app.hoshino.harness.core.HarnessEvent

/**
 * m2.19 悬浮球迷你对话卡（Mika 式）：按会话保留最近几条「你说的 / AI 回的」，只放纯文本，不进日志。
 * 由 HarnessEvent 流驱动：UserMessage 一条，AssistantDelta 按 id 累加。
 */
class MiniChatLog(private val cap: Int = 30) {
    /** [status]：AI 这条上方的小灰字（Mika 式「没办成」「已停止」），null = 正常回复。 */
    data class Line(val id: String, val user: Boolean, val text: String, val status: String? = null)

    private val bySession = HashMap<String, MutableList<Line>>()

    /** Returns true when the session's lines changed. */
    @Synchronized
    fun onEvent(e: HarnessEvent): Boolean {
        val list = bySession.getOrPut(e.sessionId) { mutableListOf() }
        when (e) {
            is HarnessEvent.UserMessage -> {
                if (e.text.isBlank() || list.any { it.id == e.id }) return false
                list += Line(e.id, true, e.text.trim())
            }
            is HarnessEvent.AssistantDelta -> {
                if (e.delta.isEmpty()) return false
                val i = list.indexOfLast { it.id == e.id && !it.user }
                if (i >= 0) list[i] = list[i].copy(text = list[i].text + e.delta) else list += Line(e.id, false, e.delta)
            }
            // m2.22：请求失败（内核发出的 error: 提示）→ 一条「没办成」+ 原因；用户停止 → 「已停止」。
            is HarnessEvent.Notice -> {
                if (!e.id.startsWith("error:") || list.any { it.id == e.id }) return false
                val reason = e.text.substringAfter("：", e.text).trim()
                list += Line(e.id, false, reason, status = "没办成")
            }
            is HarnessEvent.TurnFinished -> {
                if (!e.cancelled) return false
                val i = list.indexOfLast { true }
                if (i >= 0 && !list[i].user) { if (list[i].status != null) return false; list[i] = list[i].copy(status = "已停止") }
                else list += Line("stop:${e.turnId}", false, "", status = "已停止")
            }
            else -> return false
        }
        while (list.size > cap) list.removeAt(0)
        return true
    }

    @Synchronized
    fun lines(sessionId: String?, last: Int = 8): List<Line> =
        sessionId?.let { bySession[it] }?.filter { it.text.isNotBlank() || it.status != null }?.takeLast(last)?.map { it.copy(text = it.text.trim()) } ?: emptyList()
}
