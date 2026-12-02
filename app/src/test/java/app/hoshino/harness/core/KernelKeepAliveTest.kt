package app.hoshino.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class KernelKeepAliveTest {
    private val opt = KernelKeepAlive.Option.HalfHour
    @Test fun alwaysNeverStops() = assertFalse(KernelKeepAlive.shouldStop(KernelKeepAlive.Option.Always, 0, Long.MAX_VALUE, false))
    @Test fun foregroundNeverStops() = assertFalse(KernelKeepAlive.shouldStop(opt, null, 10_000_000, false))
    @Test fun busyNeverStops() = assertFalse(KernelKeepAlive.shouldStop(opt, 0, 10_000_000, true))
    @Test fun stopsOnlyAfterIdleLimit() {
        assertFalse(KernelKeepAlive.shouldStop(opt, 1000, 1000 + 30 * 60_000L - 1, false))
        assertTrue(KernelKeepAlive.shouldStop(opt, 1000, 1000 + 30 * 60_000L, false))
        assertTrue(KernelKeepAlive.shouldStop(KernelKeepAlive.Option.OnExit, 0, 15_000, false))
        assertFalse(KernelKeepAlive.shouldStop(KernelKeepAlive.Option.OnExit, 0, 14_999, false))
    }
    @Test fun unknownKeyMeansAlways() { assertEquals(KernelKeepAlive.Option.Always, KernelKeepAlive.Option.of(null)); assertEquals(KernelKeepAlive.Option.TenMinutes, KernelKeepAlive.Option.of("10m")) }
    @Test fun processStartPrewarmRespectsUserChoices() {
        assertTrue(KernelKeepAlive.prewarmOnProcessStart(true, false, KernelKeepAlive.Option.Always, false))
        assertFalse(KernelKeepAlive.prewarmOnProcessStart(false, false, KernelKeepAlive.Option.Always, false))
        assertFalse("user tapped 停止", KernelKeepAlive.prewarmOnProcessStart(true, true, KernelKeepAlive.Option.Always, false))
        assertFalse("退出即停 means no background kernel", KernelKeepAlive.prewarmOnProcessStart(true, false, KernelKeepAlive.Option.OnExit, false))
        assertFalse(KernelKeepAlive.prewarmOnProcessStart(true, false, KernelKeepAlive.Option.TenMinutes, true))
    }
    @Test fun offlineHistoryParsesDshJsonl() {
        val f = Files.createTempFile("session", ".jsonl").toFile()
        f.writeText(listOf(
            """{"id":"s1","createdAt":"2026-11-30T10:00:00Z","cwd":"/root/workspace"}""",
            """{"event":{"seq":1,"type":"user/message","time":"2026-11-30T10:01:00Z","data":{"text":"hi"}}}""",
            """{"event":{"seq":2,"type":"session/title","data":{"title":"打招呼"}}}""",
            "not json",
            """{"seq":3,"type":"assistant/message","time":1796040000000,"data":{"text":"hello"}}""",
        ).joinToString("\n"))
        val e = OriginalSessionHistory.parse(f)
        assertNotNull(e); e!!
        assertEquals("s1", e.id); assertEquals("打招呼", e.title); assertEquals(listOf(1, 2, 3), e.events.map { it.getInt("seq") }); assertEquals(1796040000000L, e.updated)
        f.writeText(""); assertNull(OriginalSessionHistory.parse(f))
    }
}
