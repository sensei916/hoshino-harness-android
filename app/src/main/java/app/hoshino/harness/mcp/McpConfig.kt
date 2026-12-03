package app.hoshino.harness.mcp

import org.json.JSONArray
import org.json.JSONObject

/**
 * m2.31 MCP 服务器配置（App 侧的唯一来源；内核经桥 `mcp-config` 拉取）。
 * 与内核 plugins/hoshino-mcp/core.ts 同口径：导入通用 `mcpServers` JSON（Claude Desktop / Cursor / VS Code），
 * 远程地址只许 https 公网与本机回环（http 只许本机），禁局域网私有段与 .local。纯函数，单测见 McpConfigTest。
 */
enum class McpMode(val wire: String, val label: String) { Auto("auto", "自动"), Streamable("http", "Streamable HTTP"), Sse("sse", "旧版 SSE") }

data class McpServerConfig(
    val name: String,
    val stdio: Boolean,
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val cwd: String = "",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val mode: McpMode = McpMode.Auto,
    val enabled: Boolean = true,
    val trusted: Boolean = false,
    val disabledTools: Set<String> = emptySet(),
    val timeoutMs: Long? = null,
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val oauthScope: String = "",
) {
    /** 列表里显示的目标：命令行或 URL。 */
    val target: String get() = if (stdio) (listOf(command) + args).joinToString(" ") { if (it.any(Char::isWhitespace)) "\"$it\"" else it } else url
    val transportLabel: String get() = if (stdio) "stdio" else when (mode) { McpMode.Sse -> "SSE"; else -> "HTTP" }
}

object McpConfig {
    private val NAME = Regex("[^A-Za-z0-9_-]+")
    fun serverName(raw: String): String = raw.trim().replace(NAME, "_").trim('_').take(32).ifEmpty { "server" }

    // ---------------------------------------------------------------- 地址校验
    private fun ipv4(host: String): List<Int>? {
        val m = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(host) ?: return null
        val p = m.groupValues.drop(1).map { it.toInt() }
        return if (p.all { it <= 255 }) p else null
    }
    fun isLoopback(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "::1") return true
        return ipv4(h)?.first() == 127
    }
    fun isPrivate(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        ipv4(h)?.let { (a, b) -> return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || a == 0 || (a == 100 && b in 64..127) }
        if (':' in h) {
            if (h == "::") return true
            Regex("^::ffff:(\\d+\\.\\d+\\.\\d+\\.\\d+)$").matchEntire(h)?.let { val v4 = it.groupValues[1]; return isPrivate(v4) || isLoopback(v4) }
            return h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb") || h.startsWith("fc") || h.startsWith("fd")
        }
        return false
    }
    /** null = 允许；否则中文原因。规则见 docs/m2.31-mcp.md「网络限制」。 */
    fun checkUrl(raw: String): String? {
        val m = Regex("^(https?)://(?:([^@/?#]*)@)?(\\[[^\\]]+\\]|[^:/?#]+)(?::(\\d+))?([/?#].*)?$", RegexOption.IGNORE_CASE).matchEntire(raw.trim())
            ?: return if (raw.trim().matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*"))) "只支持 http(s) 地址" else "地址格式不对"
        val scheme = m.groupValues[1].lowercase()
        if (m.groupValues[2].isNotEmpty()) return "地址里不要带用户名密码，请改用请求头"
        val host = m.groupValues[3].lowercase()
        m.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull()?.let { if (it !in 1..65535) return "端口不对" }
        if (isLoopback(host)) return null
        if (scheme == "http") return "http 只允许本机（127.0.0.1 / localhost）；远程服务器请用 https"
        if (isPrivate(host)) return "不允许连接局域网/私有地址"
        val bare = host.removePrefix("[").removeSuffix("]")
        if ('.' !in bare && ':' !in bare) return "不允许无域名后缀的局域网主机名"
        if (Regex("\\.(local|lan|home|internal|localdomain|home\\.arpa)$").containsMatchIn(bare)) return "不允许 .local 等局域网域名"
        return null
    }

    // ---------------------------------------------------------------- 导入
    private fun JSONObject?.strMap(): Map<String, String> {
        if (this == null) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (k in keys()) { val v = opt(k); if (v != null && v != JSONObject.NULL) out[k] = v.toString() }
        return out
    }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { opt(it).toString() }
    private fun modeOf(type: String): McpMode = when (type.lowercase().replace(Regex("[-_ ]"), "")) {
        "sse" -> McpMode.Sse
        "http", "streamablehttp", "streamable", "shttp" -> McpMode.Streamable
        else -> McpMode.Auto
    }

    fun fromEntry(name: String, o: JSONObject): McpServerConfig {
        val base = McpServerConfig(
            name = serverName(name), stdio = true,
            enabled = if (o.optBoolean("disabled", false)) false else o.optBoolean("enabled", true),
            trusted = o.optBoolean("trusted", false),
            disabledTools = o.optJSONArray("disabledTools").strings().toSet(),
            timeoutMs = (o.opt("timeoutMs") ?: o.opt("timeout"))?.toString()?.toLongOrNull()?.takeIf { it > 0 }?.coerceAtMost(600000),
        )
        val command = o.optString("command").trim()
        val url = listOf("url", "serverUrl", "httpUrl").map { o.optString(it).trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        if (command.isNotEmpty()) return base.copy(command = command, args = o.optJSONArray("args").strings(), env = o.optJSONObject("env").strMap(), cwd = o.optString("cwd"))
        if (url.isNotEmpty()) {
            checkUrl(url)?.let { throw IllegalArgumentException("服务器 $name：$it") }
            val oauth = o.optJSONObject("oauth")
            return base.copy(stdio = false, url = url, headers = o.optJSONObject("headers").strMap(), mode = modeOf(o.optString("type").ifEmpty { o.optString("transport") }),
                oauthClientId = oauth?.optString("clientId").orEmpty(), oauthClientSecret = oauth?.optString("clientSecret").orEmpty(), oauthScope = oauth?.optString("scope").orEmpty())
        }
        throw IllegalArgumentException("服务器 $name 既没有 command（本地 stdio）也没有 url（远程 HTTP）")
    }

    /** 粘贴导入：{mcpServers}/{servers}/{mcp:{servers}}/名字映射/单条（带 name）/数组。 */
    fun parse(text: String): List<McpServerConfig> {
        val t = text.trim()
        require(t.isNotEmpty()) { "配置为空" }
        if (t.startsWith("[")) {
            val arr = runCatching { JSONArray(t) }.getOrElse { throw IllegalArgumentException("不是合法 JSON") }
            return (0 until arr.length()).map { i -> val o = arr.getJSONObject(i); fromEntry(o.optString("name", "server${i + 1}"), o) }
        }
        val o = runCatching { JSONObject(t) }.getOrElse { throw IllegalArgumentException("不是合法 JSON") }
        val map = o.optJSONObject("mcpServers") ?: o.optJSONObject("servers") ?: o.optJSONObject("mcp")?.let { it.optJSONObject("servers") ?: it.optJSONObject("mcpServers") }
        if (map != null) return map.keys().asSequence().toList().map { fromEntry(it, map.getJSONObject(it)) }
        if (o.has("command") || o.has("url") || o.has("serverUrl")) return listOf(fromEntry(o.optString("name", "server"), o))
        val rows = o.keys().asSequence().toList().mapNotNull { k -> o.optJSONObject(k)?.takeIf { it.has("command") || it.has("url") || it.has("serverUrl") }?.let { k to it } }
        require(rows.isNotEmpty()) { "没有找到 mcpServers / servers 配置" }
        return rows.map { (k, v) -> fromEntry(k, v) }
    }

    // ---------------------------------------------------------------- 序列化
    /** 完整条目（含密钥），只经 127.0.0.1 带令牌的桥交给内核，不落明文文件。 */
    fun entry(c: McpServerConfig, withSecrets: Boolean = true): JSONObject {
        val o = JSONObject()
        if (c.stdio) {
            o.put("command", c.command).put("args", JSONArray(c.args))
            if (c.env.isNotEmpty()) o.put("env", JSONObject().apply { c.env.forEach { (k, v) -> put(k, if (withSecrets) v else "") } })
            if (c.cwd.isNotBlank()) o.put("cwd", c.cwd)
        } else {
            o.put("url", c.url)
            if (c.mode != McpMode.Auto) o.put("type", c.mode.wire)
            if (c.headers.isNotEmpty()) o.put("headers", JSONObject().apply { c.headers.forEach { (k, v) -> put(k, if (withSecrets) v else "") } })
            if (c.oauthClientId.isNotBlank() || c.oauthScope.isNotBlank() || c.oauthClientSecret.isNotBlank())
                o.put("oauth", JSONObject().apply { if (c.oauthClientId.isNotBlank()) put("clientId", c.oauthClientId); if (c.oauthScope.isNotBlank()) put("scope", c.oauthScope); if (withSecrets && c.oauthClientSecret.isNotBlank()) put("clientSecret", c.oauthClientSecret) })
        }
        if (!c.enabled) o.put("disabled", true)
        if (c.trusted) o.put("trusted", true)
        if (c.disabledTools.isNotEmpty()) o.put("disabledTools", JSONArray(c.disabledTools.sorted()))
        c.timeoutMs?.let { o.put("timeoutMs", it) }
        return o
    }
    fun toKernel(list: List<McpServerConfig>): JSONObject = JSONObject().put("mcpServers", JSONObject().apply { list.forEach { put(it.name, entry(it)) } })

    // ---------------------------------------------------------------- 表单辅助
    /** 「npx -y @scope/pkg "/path with space"」→ 命令 + 参数（支持单双引号与反斜杠转义）。 */
    fun splitCommand(line: String): List<String> {
        val out = mutableListOf<String>(); val cur = StringBuilder(); var quote: Char? = null; var escape = false; var any = false
        for (ch in line.trim()) {
            when {
                escape -> { cur.append(ch); escape = false }
                ch == '\\' && quote != '\'' -> escape = true
                quote != null -> if (ch == quote) quote = null else cur.append(ch)
                ch == '"' || ch == '\'' -> { quote = ch; any = true }
                ch.isWhitespace() -> { if (cur.isNotEmpty() || any) { out += cur.toString(); cur.clear(); any = false } }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty() || any) out += cur.toString()
        return out
    }
    /** 每行 KEY=value。 */
    fun parseEnv(text: String): Map<String, String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }.filterKeys { it.isNotEmpty() }
    /** 每行「Name: value」；只写一个令牌时当作 Authorization: Bearer。 */
    fun parseHeaders(text: String): Map<String, String> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size == 1 && ':' !in lines[0]) return mapOf("Authorization" to if (lines[0].startsWith("Bearer ", true)) lines[0] else "Bearer ${lines[0]}")
        return lines.filter { ':' in it }.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }.filterKeys { it.isNotEmpty() }
    }
    fun formatEnv(m: Map<String, String>) = m.entries.joinToString("\n") { "${it.key}=${it.value}" }
    fun formatHeaders(m: Map<String, String>) = m.entries.joinToString("\n") { "${it.key}: ${it.value}" }

    /** 表单 → 配置；不合法时抛中文原因。 */
    fun fromForm(name: String, stdio: Boolean, target: String, extra: String, mode: McpMode = McpMode.Auto): McpServerConfig {
        val n = serverName(name)
        if (stdio) {
            val parts = splitCommand(target)
            require(parts.isNotEmpty()) { "请填写启动命令" }
            return McpServerConfig(n, true, command = parts.first(), args = parts.drop(1), env = parseEnv(extra))
        }
        val url = target.trim()
        require(url.isNotEmpty()) { "请填写服务器地址" }
        checkUrl(url)?.let { throw IllegalArgumentException(it) }
        return McpServerConfig(n, false, url = url, headers = parseHeaders(extra), mode = mode)
    }
}
