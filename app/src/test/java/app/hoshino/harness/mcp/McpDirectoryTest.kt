package app.hoshino.harness.mcp

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpDirectoryTest {
    private val entries = parseMcpDirectory(File("src/main/assets/mcp-directory.json").readText())

    @Test fun bundledPresetsKeepApprovalAndUseTheExistingConfigParser() {
        assertEquals(3, entries.size)
        assertEquals(entries.size, entries.map { it.config.name }.distinct().size)
        assertTrue(entries.none { it.config.trusted })
        assertEquals("/root/workspace", entries.single { it.config.stdio }.config.args.last())
        assertTrue(entries.filterNot { it.config.stdio }.all { McpConfig.checkUrl(it.config.url) == null })
    }

    @Test fun githubRequiresTokenAndPreservesReadOnlyToolset() {
        val github = entries.single { it.tokenRequired }
        assertNotNull(runCatching { github.configure("") }.exceptionOrNull())
        assertNotNull(runCatching { github.configure("two words") }.exceptionOrNull())
        val configured = github.configure("example_secret")
        assertEquals("Bearer example_secret", configured.headers["Authorization"])
        assertEquals("true", configured.headers["X-MCP-Readonly"])
        assertTrue(configured.headers.getValue("X-MCP-Toolsets").contains("pull_requests"))
        assertFalse(github.config.headers.containsKey("Authorization"))
        assertFalse(McpConfig.entry(configured, withSecrets = false).toString().contains("example_secret"))
    }
}
