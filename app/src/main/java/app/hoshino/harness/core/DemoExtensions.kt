package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal suspend fun DemoClientState.setPluginEnabled(pluginId: String, enabled: Boolean) {
    _plugins.update { l -> l.map { if (it.id == pluginId) it.copy(enabled = enabled) else it } }
    _restart.value = true
}

internal suspend fun DemoClientState.installPluginFromGit(spec: String): Result<Plugin> {
    delay(1200)
    val m = Regex("^github:([\\w.-]+)/([\\w.-]+)(#[\\w./-]+)?$").find(spec.trim())
        ?: return Result.failure<Plugin>(IllegalArgumentException("格式应为 github:owner/repo#ref"))
    val repo = m.groupValues[2]
    val ref = m.groupValues[3].removePrefix("#").ifBlank { "main" }
    val p = Plugin(nid("p"), repo, "${m.groupValues[1]}/$repo", ref, true, PluginSource.Git, PluginCategory.Tool, "从 $spec 安装")
    _plugins.update { it + p }
    _restart.value = true
    return Result.success(p)
}

internal suspend fun DemoClientState.linkLocalPlugin(path: String): Result<Plugin> {
    delay(400)
    if (path.isBlank()) return Result.failure<Plugin>(IllegalArgumentException("路径不能为空"))
    val name = path.trimEnd('/').substringAfterLast('/')
    val p = Plugin(nid("p"), name, "local:$name", "dev", true, PluginSource.Local, PluginCategory.Tool, path)
    _plugins.update { it + p }
    _restart.value = true
    return Result.success(p)
}

internal suspend fun DemoClientState.removePlugin(pluginId: String) {
    _plugins.update { l -> l.filterNot { it.id == pluginId } }
    _restart.value = true
}

internal suspend fun DemoClientState.readPluginConfig(pluginId: String): String =
    pluginConfigs[pluginId] ?: "{\n  \"enabled\": true,\n  \"options\": {}\n}"

internal suspend fun DemoClientState.writePluginConfig(pluginId: String, content: String) {
    pluginConfigs[pluginId] = content
    _restart.value = true
}

internal suspend fun DemoClientState.setSkillEnabled(skillId: String, enabled: Boolean) =
    _skills.update { l -> l.map { if (it.id == skillId) it.copy(enabled = enabled) else it } }

internal suspend fun DemoClientState.createSkill(name: String, description: String, content: String) =
    _skills.update { it + Skill(nid("sk"), name, description, true, "工作区", content) }

internal suspend fun DemoClientState.upsertMcpServer(server: McpServer) {
    val s = if (server.tools.isEmpty()) server.copy(status = McpStatus.Connecting) else server
    _mcp.update { l -> if (l.any { it.id == s.id }) l.map { if (it.id == s.id) s else it } else l + s }
    scope.launch {
        delay(1200)
        _mcp.update { l ->
            l.map {
                if (it.id == s.id && it.status == McpStatus.Connecting) {
                    it.copy(status = McpStatus.Connected, tools = listOf(McpTool("ping", "连通性检查", true), McpTool("query", "查询", true)))
                } else it
            }
        }
    }
}

internal suspend fun DemoClientState.removeMcpServer(serverId: String) = _mcp.update { l -> l.filterNot { it.id == serverId } }

internal suspend fun DemoClientState.setMcpToolEnabled(serverId: String, toolName: String, enabled: Boolean) = _mcp.update { l ->
    l.map { s -> if (s.id != serverId) s else s.copy(tools = s.tools.map { if (it.name == toolName) it.copy(enabled = enabled) else it }) }
}

internal suspend fun DemoClientState.upsertHook(hook: Hook) = _hooks.update { l ->
    if (l.any { it.id == hook.id }) l.map { if (it.id == hook.id) hook else it } else l + hook
}

internal suspend fun DemoClientState.removeHook(hookId: String) = _hooks.update { l -> l.filterNot { it.id == hookId } }

internal suspend fun DemoClientState.upsertWebhook(rule: WebhookRule) = _webhooks.update { l ->
    if (l.any { it.id == rule.id }) l.map { if (it.id == rule.id) rule else it } else l + rule
}

internal suspend fun DemoClientState.removeWebhook(ruleId: String) = _webhooks.update { l -> l.filterNot { it.id == ruleId } }
