package app.hoshino.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m3.4 删除 / 撤回 / 编辑 / 重试的区间规则、隐藏区间持久化、人话错误卡映射。 */
class MessageOpsTest {
    private fun u(seq: Int, text: String = "q$seq") = ChatItem.User("e:$seq", text, emptyList(), steer = false)
    private fun a(id: String) = ChatItem.Assistant(id, "answer", streaming = false)
    private val items: List<ChatItem> = listOf(u(1), ChatItem.Notice("e:2", "n"), a("e:5"), u(7), a("a:live"), ChatItem.User("steer:x", "插话", emptyList(), steer = true), a("e:12"))

    @Test fun roundIsUserMessageUntilNextUserMessage() {
        val first = MessageOps.roundOf(items, "e:5")!!
        assertEquals(0, first.fromIndex); assertEquals(3, first.toIndex)
        assertEquals(1 to 7, MessageOps.seqRange(items, first))
        // 插话不算新一轮
        val last = MessageOps.roundOf(items, "e:12")!!
        assertEquals(3, last.fromIndex); assertEquals(items.size, last.toIndex)
        assertEquals(7 to null, MessageOps.seqRange(items, last))
        assertEquals(listOf("e:7", "a:live", "steer:x", "e:12"), last.ids(items))
    }

    @Test fun tailDropsEverythingAfterAndLastRoundDetection() {
        val tail = MessageOps.tailFrom(items, "e:1")!!
        assertEquals(items.size, tail.toIndex)
        assertEquals(1 to null, MessageOps.seqRange(items, tail))
        assertTrue(MessageOps.isLastRound(items, "e:7"))
        assertFalse(MessageOps.isLastRound(items, "e:1"))
        assertNull(MessageOps.roundOf(items, "missing"))
        assertNull(MessageOps.roundOf(listOf(a("e:3")), "e:3"))
    }

    @Test fun hiddenRangesMergeAndRoundTrip() {
        val r = HiddenRanges().plus(5, 9).plus(9, 12).plus(20, 22).plus(3, 3)
        assertEquals("5-12,20-22", r.serialize())
        assertTrue(5 in r); assertTrue(11 in r); assertFalse(12 in r); assertFalse(4 in r)
        assertEquals(r, HiddenRanges.parse(r.serialize()))
        assertTrue(HiddenRanges.parse("garbage,7-2,-").isEmpty)
    }

    @Test fun errorsMapToOneSentenceAndOneFix() {
        assertEquals(StabilityErrors.Action.Settings, StabilityErrors.describe(null, 401, "bad key").second)
        assertEquals(StabilityErrors.Action.Settings, StabilityErrors.describe(null, 402, "insufficient_quota").second)
        assertEquals(StabilityErrors.Action.Settings, StabilityErrors.describe(null, 404, "model not found").second)
        assertEquals(StabilityErrors.Action.Compact, StabilityErrors.describe("CONTEXT_WINDOW_EXCEEDED", null, null).second)
        assertEquals(StabilityErrors.Action.Compact, StabilityErrors.describe(null, 413, "Payload Too Large").second)
        assertEquals(StabilityErrors.Action.DropImages, StabilityErrors.describe(null, 400, "image_url is not supported").second)
        assertEquals(StabilityErrors.Action.Retry, StabilityErrors.describe(null, null, "429: rate limited").second)
        assertEquals(StabilityErrors.Action.Retry, StabilityErrors.describe("TRANSPORT", null, "terminated").second)
        val text = StabilityErrors.noticeText("服务商现在访问太挤", StabilityErrors.Action.Retry, "请求未完成（HTTP 429）：Too many requests")
        val info = StabilityErrors.parse(text)!!
        assertEquals("服务商现在访问太挤", info.reason); assertEquals(StabilityErrors.Action.Retry, info.action)
        assertTrue(info.technical.contains("HTTP 429"))
        assertNull(StabilityErrors.parse("普通提示"))
    }
}
