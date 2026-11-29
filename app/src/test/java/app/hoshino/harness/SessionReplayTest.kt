package app.hoshino.harness

import app.hoshino.harness.core.SessionReplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionReplayTest {
    private val export = """
    {"format":"hoshino-session-export","version":1,"session":{"title":""},"events":[
     {"seq":1,"type":"session/title","time":1000,"data":{"title":"查天气 </script><b>x</b>"}},
     {"seq":2,"type":"user/message","time":1001,"data":{"turn":1,"source":{"kind":"user"},"content":[{"type":"text","text":"北京明天天气？"}]}},
     {"seq":3,"type":"assistant/message","time":1002,"data":{"turn":1,"message":{"content":[{"type":"reasoning","text":"需要查一下"},{"type":"text","text":""}]}}},
     {"seq":4,"type":"tool/call","time":1003,"data":{"turn":1,"callId":"c1","name":"web_fetch","arguments":"{\"url\":\"https://example.com\"}"}},
     {"seq":5,"type":"tool/result","time":1004,"data":{"turn":1,"message":{"toolCallId":"c1","isError":false,"content":[{"type":"text","text":"晴 3~12°C"}]}}},
     {"seq":6,"type":"assistant/message","time":1005,"data":{"turn":1,"message":{"content":[{"type":"text","text":"明天**晴**，3~12°C。"}]}}},
     {"seq":7,"type":"user/message","time":1006,"data":{"turn":2,"source":{"kind":"hoshino-stop-note"},"content":[{"type":"text","text":"内部"}]}},
     {"seq":8,"type":"turn/end","time":1007,"data":{"turn":2,"reason":{"kind":"aborted"}}}
    ]}""".trimIndent()

    @Test fun parsesConversationInOrder() {
        val (title, items) = SessionReplay.entries(export)
        assertEquals("查天气 </script><b>x</b>", title)
        assertEquals(listOf("user", "think", "tool", "ai", "stop"), items.map { it.kind })
        val tool = items[2]
        assertEquals("web_fetch", tool.name)
        assertEquals("晴 3~12°C", tool.text)
        assertTrue(tool.detail.contains("example.com"))
    }

    @Test fun htmlIsSelfContainedAndScriptSafe() {
        val html = SessionReplay.html(export, 0L)
        assertTrue(html.startsWith("<!doctype html>"))
        // Title escaped in <title>, and no raw </script> from data that could break out of the JSON block.
        assertTrue(html.contains("查天气 &lt;/script&gt;"))
        val data = html.substringAfter("type=\"application/json\">").substringBefore("</script>")
        assertTrue(data.contains("北京明天天气"))
        assertFalse(html.contains("http://") || html.contains("src=\"http"))
    }

    @Test fun longToolOutputTruncated() {
        val big = "a".repeat(SessionReplay.MAX_TOOL_OUTPUT + 50)
        val json = """{"events":[{"seq":1,"type":"tool/call","time":1,"data":{"callId":"c","name":"bash","arguments":"{}"}},
          {"seq":2,"type":"tool/result","time":2,"data":{"message":{"toolCallId":"c","content":[{"type":"text","text":"$big"}]}}}]}"""
        val t = SessionReplay.entries(json).second.single()
        assertTrue(t.text.length < big.length)
        assertTrue(t.text.contains("省略"))
    }

    @Test fun garbageGivesEmpty() = assertEquals(0, SessionReplay.entries("not json").second.size)
}
