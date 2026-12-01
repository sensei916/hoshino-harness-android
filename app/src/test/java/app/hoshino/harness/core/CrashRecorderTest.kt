package app.hoshino.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.27 崩溃记录：格式含版本、设备、栈、cause 与悬浮层事件；标题取异常行。 */
class CrashRecorderTest {
    @Test fun formatHasEverything() {
        val e = IllegalStateException("boom", RuntimeException("root"))
        val text = CrashRecorder.format("main", e, "0.2.1-m2.27 (236)", 0L, "Xiaomi 24129PN74C", "Android 15 (SDK 35)", listOf("最近悬浮层事件" to listOf("12:00:00.000 card: pick photo")))
        assertTrue(text.contains("版本: 0.2.1-m2.27 (236)"))
        assertTrue(text.contains("设备: Xiaomi 24129PN74C"))
        assertTrue(text.contains("线程: main"))
        assertTrue(text.contains("java.lang.IllegalStateException: boom"))
        assertTrue(text.contains("Caused by: java.lang.RuntimeException: root"))
        assertTrue(text.contains("--- 最近悬浮层事件 ---"))
        assertTrue(text.contains("card: pick photo"))
        assertEquals("java.lang.IllegalStateException: boom", CrashRecorder.headline(text.lines()))
    }

    @Test fun headlineFallback() { assertEquals("未知异常", CrashRecorder.headline(listOf("x"))) }
}
