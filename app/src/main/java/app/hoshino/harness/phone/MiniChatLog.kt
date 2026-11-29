package app.hoshino.harness.phone

import app.hoshino.harness.core.HarnessEvent

/**
 * m2.19 悬浮球迷你对话卡（Mika 式）：按会话保留最近几条「你说的 / AI 回的」，只放纯文本，不进日志。
 * 由 HarnessEvent 流驱动：UserMessage 一条，AssistantDelta 按 id 累加。
 */
class MiniChatLog(private val cap: Int = 30) {
    data class Line(val id: String, val user: Boolean, val text: String)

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
            else -> return false
        }
        while (list.size > cap) list.removeAt(0)
        return true
    }

    @Synchronized
    fun lines(sessionId: String?, last: Int = 8): List<Line> =
        sessionId?.let { bySession[it] }?.filter { it.text.isNotBlank() }?.takeLast(last)?.map { it.copy(text = it.text.trim()) } ?: emptyList()
}
