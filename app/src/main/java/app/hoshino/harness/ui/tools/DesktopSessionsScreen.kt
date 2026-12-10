package app.hoshino.harness.ui.tools

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DesktopSession
import app.hoshino.harness.core.DesktopSessions
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SecureKeyScope
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DesktopSessionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("desktop-sessions", Context.MODE_PRIVATE) }
    var origin by remember { mutableStateOf(preferences.getString("origin", "").orEmpty()) }
    var token by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    var desktop by remember { mutableStateOf<DesktopSessions?>(null) }
    var sessions by remember { mutableStateOf<List<DesktopSession>>(emptyList()) }
    var current by remember { mutableStateOf<DesktopSession?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = HoshinoTheme.colors
    val type = HoshinoTheme.type
    var showPairedView by remember { mutableStateOf(false) }
    val connection = desktop
    DisposableEffect(connection) { onDispose { connection?.close() } }

    fun perform(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                problem = failure
            } finally {
                busy = false
            }
        }
    }

    if (showPairedView && connection == null) {
        DesktopRemotePanel(onBack = { showPairedView = false })
        return
    }
    if (connection == null) {
        SecureKeyScope()
        PageScaffold("电脑上的 DSH", onBack, actions = {
            HButton("已配对画面", { token = ""; problem = null; showPairedView = true },
                style = BtnStyle.Ghost, compact = true, enabled = !busy)
        }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("连接你自己的 DSH Web 主机。选择主机的 HTTPS 地址，或先用 SSH 转发到手机的 127.0.0.1。令牌取自电脑端启动时打印的地址。", style = type.body, color = colors.text2)
                HTextField(origin, { origin = it.take(512) }, Modifier.fillMaxWidth(), label = "主机地址", placeholder = "https://dsh.example")
                HTextField(token, { token = it.take(512) }, Modifier.fillMaxWidth(), label = "连接令牌", password = true)
                problem?.let { Text(it, style = type.caption, color = colors.danger) }
                HButton(if (busy) "正在连接…" else "连接", {
                    perform("无法连接。请检查主机地址、证书、SSH 转发及当前启动令牌。") {
                        val next = DesktopSessions()
                        var connected = false
                        try {
                            next.connect(origin.trim(), token.trim())
                            sessions = next.sessions()
                            preferences.edit().putString("origin", origin.trim()).apply()
                            token = ""
                            desktop = next
                            connected = true
                        } finally {
                            if (!connected) next.close()
                        }
                    }
                }, enabled = !busy && origin.isNotBlank() && token.isNotBlank(), style = BtnStyle.Primary)
            }
        }
        return
    }

    val disconnected by connection.disconnected.collectAsState()
    val active = current
    BackHandler(active != null) { current = null }
    if (active == null) {
        PageScaffold("电脑上的 DSH", onBack, subtitle = origin) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HButton("刷新", { perform("无法取得会话列表") { sessions = connection.sessions() } }, enabled = !busy && !disconnected)
                    HButton("断开", { desktop = null }, enabled = !busy)
                }
                if (disconnected) Text("连接已断开，请重新连接。", style = type.caption, color = colors.danger)
                problem?.let { Text(it, style = type.caption, color = colors.danger) }
                HTextField(path, { path = it.take(2048) }, Modifier.fillMaxWidth(), label = "电脑工作目录", placeholder = "/home/me/project")
                HButton("新建远程会话", {
                    perform("未能新建会话，请检查电脑上的目录。") {
                        val id = connection.create(path.trim())
                        connection.follow(id)
                        current = DesktopSession(id, "新会话", path.trim(), false)
                        sessions = connection.sessions()
                    }
                }, enabled = !busy && !disconnected && path.startsWith('/'), style = BtnStyle.Primary)
            }
            if (sessions.isEmpty()) EmptyState("电脑上暂无会话")
            GroupCard {
                sessions.forEachIndexed { index, row ->
                    if (index > 0) Hairline()
                    ListRow(row.title, subtitle = row.path, value = if (row.running) "进行中" else null,
                        showChevron = !disconnected, onClick = if (disconnected || busy) null else ({
                            perform("无法打开这个会话") {
                                connection.follow(row.id)
                                current = row
                            }
                        }))
                }
            }
        }
        return
    }

    val messages by connection.messages.collectAsState()
    val streamed by connection.stream.collectAsState()
    val list = rememberLazyListState()
    var draft by remember(active.id) { mutableStateOf("") }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && (list.firstVisibleItemIndex == 0 || !list.canScrollForward)) {
            list.scrollToItem(messages.lastIndex)
        }
    }
    PageScaffold(active.title, { current = null }, subtitle = "电脑会话", scrollable = false) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
            items(messages, key = { it.sequence }) { message ->
                RemoteText(if (message.fromUser) "你" else "助手", message.text)
            }
            if (streamed.isNotBlank()) item("live") { RemoteText("助手正在回复", streamed) }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (disconnected) "连接已断开。请返回并重新连接。" else "任务在电脑上运行。需要主机审批时请在电脑端处理。", style = type.caption, color = colors.text2)
            problem?.let { Text(it, style = type.caption, color = colors.danger) }
            HTextField(draft, { draft = it.take(16_000) }, Modifier.fillMaxWidth(), label = "发给电脑上的 DSH", singleLine = false, minLines = 2)
            HButton(if (busy) "正在提交…" else "提交到电脑", {
                val text = draft.trim()
                perform("提交状态未知。请在电脑上核对任务队列后再试。") {
                    connection.prompt(active.id, text)
                    if (draft.trim() == text) draft = ""
                }
            }, enabled = !busy && !disconnected && draft.isNotBlank(), style = BtnStyle.Primary)
        }
    }
}

@Composable
private fun RemoteText(role: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(role, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2)
        SelectionContainer { Text(text, style = HoshinoTheme.type.body, color = HoshinoTheme.colors.text) }
    }
}
