package app.hoshino.harness.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLabelTest {
    @Test fun usesOwnSummary() = assertEquals("read · 打开配置", ToolLabel.of("read", "打开配置", "{}"))
    @Test fun nameOnlyWhenNothing() = assertEquals("noop", ToolLabel.of("noop", "noop", "{}"))
    @Test fun commandFromArgs() = assertEquals("bash · ls -la /sdcard", ToolLabel.of("bash", "bash", "{\"command\":\"ls -la /sdcard\"}"))
    @Test fun pathBeforeText() = assertEquals("write · a/b.txt", ToolLabel.of("write", "write", "{\"text\":\"hello\",\"path\":\"a/b.txt\"}"))
    @Test fun steps() = assertEquals("phone_do_steps · 3 步：tap…", ToolLabel.of("phone_do_steps", "phone_do_steps", "{\"steps\":[{\"action\":\"tap\"},{},{}]}"))
    @Test fun truncatedJson() = assertEquals("open_url · https://example.com/x", ToolLabel.of("open_url", "open_url", "{\"url\":\"https://example.com/x\",\"body\":\"aaaa"))
    @Test fun clipsLong() {
        val l = ToolLabel.of("bash", "bash", "{\"command\":\"" + "x".repeat(200) + "\"}")
        assertTrue(l.endsWith("…")); assertEquals("bash · ".length + ToolLabel.MAX, l.length)
    }
    @Test fun collapsesWhitespace() = assertEquals("bash · echo a b", ToolLabel.of("bash", "bash", "{\"command\":\"echo a\\n  b\"}"))
}
