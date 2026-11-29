package app.hoshino.harness.phone

import app.hoshino.harness.core.HarnessEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MiniChatLogTest {
    @Test fun buildsTurnsFromEvents() {
        val log = MiniChatLog()
        log.onEvent(HarnessEvent.UserMessage("s", "u1", "打开汽水音乐", emptyList()))
        log.onEvent(HarnessEvent.AssistantDelta("s", "a1", "好的，"))
        log.onEvent(HarnessEvent.AssistantDelta("s", "a1", "已打开"))
        assertEquals(listOf(true to "打开汽水音乐", false to "好的，已打开"), log.lines("s").map { it.user to it.text })
        assertEquals(emptyList<MiniChatLog.Line>(), log.lines("other"))
    }

    @Test fun capsAndIgnoresNoise() {
        val log = MiniChatLog(cap = 3)
        repeat(5) { log.onEvent(HarnessEvent.UserMessage("s", "u$it", "m$it", emptyList())) }
        assertEquals(listOf("m2", "m3", "m4"), log.lines("s").map { it.text })
        assertFalse(log.onEvent(HarnessEvent.UserMessage("s", "u4", "m4", emptyList())))
        assertFalse(log.onEvent(HarnessEvent.AssistantDone("s", "a")))
    }
}
