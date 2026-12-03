package app.hoshino.harness.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.31 MCP 配置：通用 JSON 导入、地址校验、表单解析、内核同步格式。与内核 core.ts 同口径（node 测试 m231-mcp.test.mjs）。 */
class McpConfigTest {
    @Test fun importsClaudeDesktopAndCursor() {
        val rows = McpConfig.parse("""{"mcpServers":{
            "filesystem":{"command":"npx","args":["-y","@modelcontextprotocol/server-filesystem","/root/workspace"],"env":{"API_KEY":"k-123"}},
            "remote":{"url":"https://api.example.com/mcp","headers":{"Authorization":"Bearer t"}},
            "legacy":{"url":"https://old.example.com/sse","type":"sse","disabled":true},
            "vscode":{"type":"http","url":"https://vs.example.com/mcp"}}}""")
        // JVM 单测的 org.json 不保序（Android 上保序），按名字取。
        assertEquals(setOf("filesystem", "remote", "legacy", "vscode"), rows.map { it.name }.toSet())
        val byName = rows.associateBy { it.name }
        val ordered = listOf("filesystem", "remote", "legacy", "vscode").map { byName.getValue(it) }
        assertTrue(ordered[0].stdio); assertEquals("npx", ordered[0].command); assertEquals(3, ordered[0].args.size); assertEquals("k-123", ordered[0].env["API_KEY"])
        assertFalse(ordered[1].stdio); assertEquals(McpMode.Auto, ordered[1].mode); assertEquals("Bearer t", ordered[1].headers["Authorization"])
        assertEquals(McpMode.Sse, ordered[2].mode); assertFalse(ordered[2].enabled)
        assertEquals(McpMode.Streamable, ordered[3].mode)
    }
    @Test fun importsOtherShapes() {
        assertEquals("uvx", McpConfig.parse("""{"servers":{"time":{"command":"uvx","args":["mcp-server-time"]}}}""").single().command)
        assertEquals("one", McpConfig.parse("""{"name":"one","url":"http://127.0.0.1:3000/mcp"}""").single().name)
        assertEquals(2, McpConfig.parse("""[{"name":"a","command":"x"},{"name":"b","url":"https://b.example.com/mcp"}]""").size)
        assertEquals("a", McpConfig.parse("""{"a":{"command":"x"}}""").single().name)
        assertEquals("my_server", McpConfig.parse("""{"mcpServers":{"my server!":{"command":"x"}}}""").single().name)
    }
    @Test fun rejectsBadConfig() {
        assertThrows(IllegalArgumentException::class.java) { McpConfig.parse("{bad") }
        assertThrows(IllegalArgumentException::class.java) { McpConfig.parse("""{"mcpServers":{"x":{}}}""") }
        val lan = assertThrows(IllegalArgumentException::class.java) { McpConfig.parse("""{"mcpServers":{"nas":{"url":"https://192.168.1.10/mcp"}}}""") }
        assertTrue(lan.message!!.contains("局域网"))
    }
    @Test fun addressRules() {
        for (ok in listOf("https://mcp.example.com/mcp", "http://127.0.0.1:8080/mcp", "http://localhost:3000/sse", "https://[::1]/mcp", "https://api.githubcopilot.com/mcp/"))
            assertNull(ok, McpConfig.checkUrl(ok))
        for (bad in listOf("http://mcp.example.com/mcp", "https://10.1.2.3/", "https://172.16.0.1/", "https://172.31.255.1/", "https://192.168.0.1/", "https://169.254.169.254/",
            "https://printer.local/mcp", "https://nas/mcp", "https://[fe80::1]/", "https://[fd12::1]/", "ftp://example.com", "https://user:pw@example.com/", "not a url"))
            assertNotNull(bad, McpConfig.checkUrl(bad))
        assertNull(McpConfig.checkUrl("https://172.15.0.1/"))
    }
    @Test fun formParsing() {
        assertEquals(listOf("npx", "-y", "pkg", "/path with space"), McpConfig.splitCommand("npx -y pkg \"/path with space\""))
        assertEquals(listOf("a", "", "b c"), McpConfig.splitCommand("a '' 'b c'"))
        assertEquals(mapOf("A" to "1", "B" to "x=y"), McpConfig.parseEnv("A=1\n# c\nB=x=y\nbad"))
        assertEquals(mapOf("Authorization" to "Bearer abc"), McpConfig.parseHeaders("abc"))
        assertEquals(mapOf("X-Key" to "v", "Authorization" to "Bearer z"), McpConfig.parseHeaders("X-Key: v\nAuthorization: Bearer z"))
        val stdio = McpConfig.fromForm("fs", true, "npx -y @modelcontextprotocol/server-filesystem /root", "KEY=v")
        assertEquals("npx", stdio.command); assertEquals("v", stdio.env["KEY"])
        assertThrows(IllegalArgumentException::class.java) { McpConfig.fromForm("x", false, "http://example.com/mcp", "") }
        assertEquals(McpMode.Sse, McpConfig.fromForm("x", false, "https://example.com/sse", "", McpMode.Sse).mode)
    }
    @Test fun kernelFormatRoundTrips() {
        val list = McpConfig.parse("""{"mcpServers":{"a":{"command":"npx","args":["-y","x"],"env":{"T":"1"},"trusted":true,"disabledTools":["rm"]},"b":{"url":"https://b.example.com/sse","type":"sse","headers":{"H":"v"},"oauth":{"clientId":"cid","scope":"read"}}}}""")
        val kernel = McpConfig.toKernel(list)
        val back = McpConfig.parse(kernel.toString())
        assertEquals(list.sortedBy { it.name }, back.sortedBy { it.name })
        assertTrue(kernel.getJSONObject("mcpServers").getJSONObject("a").getBoolean("trusted"))
        val noSecrets = McpConfig.entry(list.first { it.name == "b" }, withSecrets = false)
        assertEquals("", noSecrets.getJSONObject("headers").getString("H"))
        assertEquals("cid", JSONObject(kernel.toString()).getJSONObject("mcpServers").getJSONObject("b").getJSONObject("oauth").getString("clientId"))
    }
}
