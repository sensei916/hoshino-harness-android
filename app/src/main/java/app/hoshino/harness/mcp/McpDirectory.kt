package app.hoshino.harness.mcp

import org.json.JSONArray

internal data class McpDirectoryEntry(
    val title: String,
    val description: String,
    val config: McpServerConfig,
    val tokenRequired: Boolean,
) {
    fun configure(token: String): McpServerConfig {
        if (!tokenRequired) return config
        val value = token.trim()
        require(value.isNotEmpty() && value.none(Char::isWhitespace)) { "请输入完整的访问令牌" }
        return config.copy(headers = config.headers + ("Authorization" to "Bearer $value"))
    }
}

internal fun parseMcpDirectory(text: String): List<McpDirectoryEntry> {
    val rows = JSONArray(text)
    return (0 until rows.length()).map { index ->
        val row = rows.getJSONObject(index)
        McpDirectoryEntry(
            title = row.getString("title"),
            description = row.getString("description"),
            config = McpConfig.fromEntry(row.getString("name"), row).copy(trusted = false),
            tokenRequired = row.optBoolean("tokenRequired"),
        )
    }
}
