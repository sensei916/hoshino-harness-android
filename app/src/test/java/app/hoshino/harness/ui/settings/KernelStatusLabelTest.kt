package app.hoshino.harness.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class KernelStatusLabelTest {
    @Test fun labels() {
        assertEquals("运行中" to 0, kernelStatusLabel(true, "已连接"))
        assertEquals("启动中…" to 1, kernelStatusLabel(false, "启动中"))
        assertEquals("重新连接中…" to 1, kernelStatusLabel(false, "重新连接"))
        assertEquals(2, kernelStatusLabel(false, "崩溃").second)
        assertEquals("未运行" to 3, kernelStatusLabel(false, "未连接"))
        assertEquals("未运行" to 3, kernelStatusLabel(false, ""))
    }
}
