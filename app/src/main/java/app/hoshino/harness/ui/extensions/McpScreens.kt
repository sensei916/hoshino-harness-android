package app.hoshino.harness.ui.extensions

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.McpServer
import app.hoshino.harness.core.McpStatus
import app.hoshino.harness.mcp.McpConfig
import app.hoshino.harness.mcp.McpMode
import app.hoshino.harness.mcp.McpDirectoryEntry
import app.hoshino.harness.mcp.parseMcpDirectory
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCard
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.settings.CollectToasts
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoColors
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * m2.31「MCP 服务器」：列表（名称、传输、状态、工具数）→ 详情（重连/授权、启用、信任、单个工具开关、日志尾部）；
 * 添加 = 表单或粘贴 Claude Desktop / Cursor 风格 JSON。设计遵守 m2.29：白底、墨色主按钮每屏一个、蓝只点缀、无阴影渐变。
 */
internal fun mcpStatusColor(s: McpStatus, c: HoshinoColors): Color = when (s) {
    McpStatus.Connected -> c.success
    McpStatus.Connecting, McpStatus.NeedsAuth -> c.warning
    McpStatus.Error -> c.danger
    McpStatus.Disabled, McpStatus.Idle, McpStatus.Offline -> c.text3
}

internal fun mcpKindLabel(s: McpServer): String = when (s.kind) {
    "stdio" -> "stdio"
    "streamable" -> "Streamable HTTP"
    "sse" -> "HTTP+SSE（旧版）"
    else -> s.transport.label
}

/** 页面打开期间每 2 秒从内核拉一次状态。 */
@Composable
private fun PollMcp(vm: ConfigViewModel) {
    // 在 Default 上轮询（真实时间），不占主线程，也不让 Compose 测试时钟一直有待办。
    LaunchedEffect(Unit) { withContext(Dispatchers.Default) { while (isActive) { runCatching { vm.client.refreshMcp() }; delay(2000) } } }
}

@Composable
fun McpScreen(vm: ConfigViewModel, onBack: () -> Unit, onOpen: (String) -> Unit = {}) {
    val servers by vm.mcpServers.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var adding by remember { mutableStateOf(false) }
    var directory by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PollMcp(vm)
    PageScaffold("MCP 服务器", onBack, actions = { if (servers.isNotEmpty()) IconBtn(HIcons.Plus, "添加服务器", { adding = true }) }) {
        if (servers.isEmpty()) {
            EmptyState("还没有 MCP 服务器", subtitle = "添加本地（stdio）或远程（HTTP）服务器，AI 就能直接调用它们的工具", icon = HIcons.Server)
            HButton("添加服务器", { adding = true }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = BtnStyle.Primary)
        } else {
            GroupCard {
                servers.forEachIndexed { i, s ->
                    if (i > 0) Hairline()
                    val tools = if (s.tools.isEmpty()) "" else " · ${s.tools.count { it.enabled }}/${s.tools.size} 个工具"
                    ListRow(
                        s.name,
                        subtitle = "${mcpKindLabel(s)} · ${s.status.label}$tools",
                        icon = HIcons.Server,
                        showChevron = true,
                        onClick = { onOpen(s.id) },
                        trailing = { StatusDot(mcpStatusColor(s.status, c)) },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        GroupCard {
            ListRow(
                "精选服务器",
                subtitle = "从常用工具开始，安装时可确认访问范围",
                icon = HIcons.Plug,
                showChevron = true,
                onClick = { directory = true },
            )
        }
        Text(
            "工具调用默认需要你的批准。可在服务器详情里管理工具与审批。",
            style = t.footnote, color = c.text3, modifier = Modifier.padding(horizontal = 32.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
    if (adding) AddMcpSheet(vm, onDone = { adding = false })
    if (directory) McpDirectorySheet(vm, servers.map { it.id }.toSet()) { directory = false }
}

@Composable
private fun McpDirectorySheet(vm: ConfigViewModel, installed: Set<String>, onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val t = HoshinoTheme.type
    val c = HoshinoTheme.colors
    var entries by remember { mutableStateOf<Result<List<McpDirectoryEntry>>?>(null) }
    var selected by remember { mutableStateOf<McpDirectoryEntry?>(null) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(assets) {
        entries = withContext(Dispatchers.IO) {
            runCatching { assets.open("mcp-directory.json").bufferedReader().use { parseMcpDirectory(it.readText()) } }
        }
    }
    HSheet(onDismiss, title = selected?.title ?: "精选服务器") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val entry = selected
            val result = entries
            when {
                result == null -> Text("正在读取目录…", style = t.caption, color = c.text2)
                result.isFailure -> Text("暂时无法读取目录，你可以手动添加服务器。", style = t.caption, color = c.danger)
                entry == null -> GroupCard {
                    result.getOrThrow().forEachIndexed { i, option ->
                        if (i > 0) Hairline()
                        val exists = option.config.name in installed
                        ListRow(
                            option.title,
                            subtitle = if (exists) "已添加" else option.description,
                            icon = if (option.config.stdio) HIcons.Folder else HIcons.Globe,
                            showChevron = true,
                            onClick = { selected = option; token = ""; error = null },
                        )
                    }
                }
                else -> {
                    val exists = entry.config.name in installed
                    Text(entry.description, style = t.body, color = c.text2)
                    Text(entry.config.target, style = t.codeSmall, color = c.text3)
                    if (entry.tokenRequired && !exists) {
                        HTextField(token, { token = it; error = null }, label = "GitHub 访问令牌", password = true)
                    }
                    error?.let { Text(it, style = t.caption, color = c.danger) }
                    if (exists) Text("已添加。可回到列表查看状态或调整工具。", style = t.caption, color = c.text2)
                    else HButton(
                        "添加服务器",
                        {
                            runCatching { entry.configure(token) }.onSuccess { config ->
                                vm.run("已添加 ${entry.title}，正在连接") {
                                    check(vm.mcpServers.value.none { it.id == config.name }) { "已经添加过这个服务器" }
                                    saveMcpServers(listOf(config))
                                }
                                onDismiss()
                            }.onFailure { error = it.message }
                        },
                        Modifier.fillMaxWidth(),
                        style = BtnStyle.Primary,
                        enabled = !entry.tokenRequired || token.isNotBlank(),
                    )
                    HButton("返回目录", { selected = null; token = ""; error = null }, style = BtnStyle.Ghost)
                }
            }
        }
    }
}

@Composable
private fun AddMcpSheet(vm: ConfigViewModel, onDone: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var tab by remember { mutableStateOf("表单") }
    var name by remember { mutableStateOf("") }
    var stdio by remember { mutableStateOf(true) }
    var target by remember { mutableStateOf("") }
    var extra by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(McpMode.Auto) }
    var json by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    HSheet(onDismiss = onDone, title = "添加 MCP 服务器") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Segmented(listOf("表单", "粘贴 JSON"), tab, { it }, { tab = it; error = null }, Modifier.fillMaxWidth())
            if (tab == "表单") {
                HTextField(name, { name = it; error = null }, label = "名称", placeholder = "filesystem")
                Segmented(listOf(true, false), stdio, { if (it) "本地 stdio" else "远程 HTTP" }, { stdio = it; error = null }, Modifier.fillMaxWidth())
                HTextField(
                    target, { target = it; error = null },
                    label = if (stdio) "启动命令" else "服务器地址",
                    placeholder = if (stdio) "npx -y @modelcontextprotocol/server-filesystem /root/workspace" else "https://example.com/mcp",
                    mono = true, singleLine = !stdio,
                    hint = if (stdio) "在内置 Linux（Alpine）里运行；npx / uvx 会自动选国内可用的镜像" else null,
                )
                HTextField(
                    extra, { extra = it; error = null },
                    label = if (stdio) "环境变量（可选）" else "请求头（可选）",
                    placeholder = if (stdio) "API_KEY=…（每行一个）" else "Authorization: Bearer …（每行一个；只填令牌也行）",
                    mono = true, singleLine = false, minLines = 2, hint = "加密保存在本机 Keystore，不写日志",
                )
                if (!stdio) {
                    Text("传输方式", style = t.caption, color = c.text2)
                    Segmented(McpMode.entries, mode, { it.label }, { mode = it }, Modifier.fillMaxWidth())
                    Text("自动：先试 Streamable HTTP，不支持再回退旧版 SSE。需要 OAuth 的服务器连接时会打开浏览器授权。", style = t.footnote, color = c.text3)
                }
            } else {
                HTextField(
                    json, { json = it; error = null }, label = "Claude Desktop / Cursor 配置",
                    placeholder = "{\n  \"mcpServers\": {\n    \"time\": { \"command\": \"uvx\", \"args\": [\"mcp-server-time\"] },\n    \"remote\": { \"url\": \"https://example.com/mcp\" }\n  }\n}",
                    mono = true, singleLine = false, minLines = 7,
                )
            }
            error?.let { Text(it, style = t.caption, color = c.danger) }
            HButton(
                if (tab == "表单") "添加" else "导入",
                {
                    val parsed = runCatching {
                        if (tab == "表单") listOf(McpConfig.fromForm(name.ifBlank { McpConfig.splitCommand(target).lastOrNull()?.substringAfterLast('/')?.substringBefore('@') ?: "server" }, stdio, target, extra, mode))
                        else McpConfig.parse(json)
                    }
                    parsed.onSuccess { list -> vm.run("已添加 ${list.joinToString("、") { it.name }}，正在连接") { saveMcpServers(list) }; onDone() }
                        .onFailure { error = it.message ?: "配置不对" }
                },
                Modifier.fillMaxWidth(), style = BtnStyle.Primary,
                enabled = if (tab == "表单") target.isNotBlank() else json.isNotBlank(),
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
fun McpDetailScreen(vm: ConfigViewModel, name: String, onBack: () -> Unit) {
    val servers by vm.mcpServers.collectAsStateWithLifecycle()
    val s = servers.firstOrNull { it.id == name }
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var confirmRemove by remember { mutableStateOf(false) }
    var showWakeProfile by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PollMcp(vm)
    if (showWakeProfile) McpWakeProfileSheet(name) { showWakeProfile = false }
    PageScaffold(name, onBack, actions = { if (s != null) IconBtn(HIcons.Trash, "移除", { confirmRemove = true }, tint = c.text3) }) {
        if (s == null) { EmptyState("服务器已移除", icon = HIcons.Server); return@PageScaffold }
        GroupCard {
            ListRow("状态", value = s.status.label, trailing = { StatusDot(mcpStatusColor(s.status, c)) })
            Hairline()
            ListRow("传输", value = mcpKindLabel(s))
            Hairline()
            ListRow(if (s.transport.name == "Stdio") "命令" else "地址", subtitle = s.target)
            if (s.serverInfo.isNotBlank()) { Hairline(); ListRow("服务器", value = s.serverInfo) }
            if (s.oauth) { Hairline(); ListRow("OAuth", value = "已授权") }
        }
        if (s.error.isNotBlank()) Text(s.error, style = t.caption, color = c.danger, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
        Spacer(Modifier.height(12.dp))
        val needsAuth = s.status == McpStatus.NeedsAuth
        HButton(
            if (needsAuth) "在浏览器中授权" else "重新连接",
            { vm.run(if (needsAuth) "已打开授权页面" else "正在重新连接") { mcpAction(name, if (needsAuth) "authorize" else "restart") } },
            Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = BtnStyle.Primary, enabled = s.enabled,
        )
        SectionLabel("设置")
        GroupCard {
            ListRow("启用", subtitle = "停用后断开连接，AI 看不到它的工具", trailing = { HSwitch(s.enabled, { on -> vm.run { setMcpEnabled(name, on) } }) })
            Hairline()
            ListRow("唤醒和休眠", subtitle = "设置唤醒方式、连接探测和空闲休眠", showChevron = true, onClick = { showWakeProfile = true })
            Hairline()
            ListRow("信任此服务器", subtitle = "调用它的工具不再逐次审批；只能在这里打开", trailing = { HSwitch(s.trusted, { on -> vm.run { setMcpTrusted(name, on) } }) })
        }
        SectionLabel(if (s.tools.isEmpty()) "工具" else "工具 · ${s.tools.count { it.enabled }}/${s.tools.size}")
        if (s.tools.isEmpty()) {
            Text(if (s.status == McpStatus.Connected) "这个服务器没有提供工具" else "连接后显示工具列表", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 32.dp))
        } else GroupCard {
            s.tools.forEachIndexed { i, tool ->
                if (i > 0) Hairline()
                ListRow(tool.name, subtitle = tool.description.ifBlank { null }, trailing = { HSwitch(tool.enabled, { on -> vm.run { setMcpToolEnabled(name, tool.name, on) } }) })
            }
        }
        if (s.resources > 0 || s.prompts > 0) Text("另有资源 ${s.resources} 个、提示词 ${s.prompts} 个（AI 用 mcp_resources / mcp_prompts 读取）", style = t.footnote, color = c.text3, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
        SectionLabel("日志")
        HCard(Modifier.padding(horizontal = 16.dp)) {
            SelectionContainer {
                Text(
                    s.logs.takeLast(40).joinToString("\n").ifBlank { "暂无日志" },
                    style = t.codeSmall, color = c.text2, modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    if (confirmRemove) HDialog("移除 MCP 服务器？", onDismiss = { confirmRemove = false }, confirmText = "移除", danger = true, onConfirm = {
        confirmRemove = false; vm.run("已移除 $name") { removeMcpServer(name) }; onBack()
    }) { Text("会断开连接、停止进程，并删除保存的配置与授权令牌。", style = t.body, color = c.text2) }
}
