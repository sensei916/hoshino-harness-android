package app.hoshino.harness.ui.workbench

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ComputeMeshPage(connected: Boolean) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(JSONObject()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    val context = LocalContext.current
    fun action(name: String) {
        if (busy || !connected) return
        busy = true
        scope.launch {
            try {
                val input = JSONObject().put("action", name)
                if (name == "pair") input.put("contact", contact.trim())
                state = controlM4("", "mesh", input)
                if (name == "pair") contact = ""
                message = when (name) {
                    "pair", "probe" -> "证书指纹及设备身份验证成功"
                    "forget" -> "本机已解除配对并清理下载缓存"
                    else -> ""
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "未能连接，请核对地址、端口、证书和手机公钥。" }
            finally { busy = false }
        }
    }
    LaunchedEffect(connected) { if (connected) action("status") }
    HivePanel(connected)
    ComputeMeshContent(state, busy, connected, message, contact, { contact = it.take(1500) }, ::action) {
        val pub = state.optString("publicKey")
        if (pub.isNotBlank()) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("手机公钥", pub))
            message = "已复制公开的设备标识"
        }
    }
}

@Composable
internal fun ComputeMeshContent(state: JSONObject, busy: Boolean, connected: Boolean, message: String, contact: String,
    onContact: (String) -> Unit, action: (String) -> Unit, copy: () -> Unit) {
    val c = HoshinoTheme.colors
    val caps = state.child("capabilities")
    val paired = state.optBoolean("paired")
    val key = state.optString("publicKey")
    M4Card {
        M4Heading("电脑算力节点", HIcons.Server, if (state.optBoolean("online")) "在线" else if (paired) "已配对" else "未配对")
        if (!connected) M4Note("请先连接本地内核。", tint = c.warning)
        if (paired) {
            Text(state.optString("host") + "  ·  " + state.optInt("port"), style = HoshinoTheme.type.title, color = c.text)
            val tasks = caps.optJSONArray("tasks").strings().map { task ->
                when (task) { "verify" -> "校验"; "blender" -> "Blender"; "transcode" -> "4K 转码"; else -> task }
            }
            M4Note(tasks.joinToString("  /  ").ifBlank { "连接后将读取电脑实际支持的任务。" })
            val last = state.optJSONObject("last")
            if (last != null) M4Note("上次传输  ↑${countText(last.optLong("sent"))} B   ↓${countText(last.optLong("received"))} B")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                M4Action("检测连接", Modifier.weight(1f), HIcons.Plug, active = true, enabled = !busy) { action("probe") }
                M4Action("解除配对", Modifier.weight(1f), enabled = !busy) { action("forget") }
            }
        } else {
            M4Note("在自有电脑上安装随附的离线节点包。启动后，按提示输入局域网地址和这部手机的公钥。")
            SelectionContainer { Text("npx hoshino-worker up", color = M4Mint, style = HoshinoTheme.type.code) }
            if (key.isNotEmpty()) {
                SelectionContainer { Text(key, style = HoshinoTheme.type.codeSmall, color = c.text2) }
                M4Action("复制手机公钥", Modifier.fillMaxWidth(), HIcons.Copy, click = copy)
            }
            OutlinedTextField(value = contact, onValueChange = onContact, label = { Text("电脑配对卡") },
                modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
            val card = remember(contact) { runCatching { JSONObject(contact) }.getOrNull() }
            if (card != null) {
                M4Note("请和电脑上的证书指纹逐位核对")
                Text(card.optString("pin"), style = HoshinoTheme.type.codeSmall, color = c.text)
            }
            M4Action("核对并连接", Modifier.fillMaxWidth(), HIcons.Link, active = true,
                enabled = connected && !busy && card != null && key.isNotBlank()) { action("pair") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = M4Mint)
        if (message.isNotEmpty()) M4Note(message)
    }
    M4Card {
        M4Heading("单台电脑的传输范围", HIcons.File)
        M4Note("只连接指定的私有地址。渲染时同步所选 GLB 或 MP4 的缺失分块。账号、会话和手机控制留在本机。")
        M4Note("电脑端可单独启用本地网站截图、Gradle 或 Cargo 测试。断线后已提交的测试不会自动重放。")
    }
}
