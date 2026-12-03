package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** m2.31：MCP 工具在步骤流里显示「调用 <server> · <tool>」，管理工具有中文动词。 */
class McpStepTest {
    private fun step(name: String, input: String = "{}") = StepRules.tool(ChatItem.Tool("t-$name", name, name, input, "", ToolStatus.Success), null)

    @Test fun mcpToolShowsServerAndTool() {
        val s = step("mcp__github__create_issue", """{"title":"Bug in login"}""")
        assertEquals("调用", s.verb); assertEquals("github · create_issue", s.target)
    }
    @Test fun splitsOnFirstDoubleUnderscore() {
        assertEquals("fs" to "read__file", StepRules.mcpParts("mcp__fs__read__file"))
        assertEquals("only" to "", StepRules.mcpParts("mcp__only"))
    }
    @Test fun managementVerbs() {
        assertEquals("添加 MCP 服务器", step("mcp_add", """{"name":"time"}""").verb)
        assertEquals("time", step("mcp_add", """{"name":"time"}""").target)
        assertEquals("授权 MCP 服务器", step("mcp_restart", """{"name":"x","authorize":true}""").verb)
        assertEquals("重连 MCP 服务器", step("mcp_restart", """{"name":"x"}""").verb)
        assertEquals("读取 MCP 资源", step("mcp_resources", """{"server":"a","uri":"file:///x"}""").verb)
        assertEquals("列出 MCP 提示词", step("mcp_prompts").verb)
    }
}
