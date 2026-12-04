package app.hoshino.harness.ui.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import app.hoshino.harness.core.McpPreview
import app.hoshino.harness.mcp.McpStore
import app.hoshino.harness.ui.chat.LiveElapsedTimer
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun McpWakeProfileSheet(server: String, close: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { McpStore.of(context) }
    val scope = rememberCoroutineScope()
    var profile by remember(server) { mutableStateOf("") }
    var ready by remember(server) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val waking by McpPreview.waking.collectAsState()
    LaunchedEffect(server) {
        profile = withContext(Dispatchers.IO) { store.secret(server, McpPreview.WAKE_PROFILE).orEmpty() }
        ready = true
    }
    fun run(operation: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { message = operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "操作没有完成。请检查配置、连接状态和服务器权限。" }
            finally { busy = false }
        }
    }
    HSheet(close, title = "唤醒和休眠") {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("配置保存在本机。留空并保存可关闭自动唤醒和休眠。")
            if (ready) HTextField(
                profile, { profile = it.take(32_768) }, label = "唤醒配置（JSON）",
                placeholder = """{"wake":[{"kind":"wol","mac":"00:11:22:33:44:55","host":"255.255.255.255"}]}""",
                singleLine = false, mono = true, minLines = 5,
            )
            waking[server]?.let { progress ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (progress.phase == "sleeping") "正在休眠" else "正在等待服务器上线")
                    LiveElapsedTimer(progress.startedAt, HoshinoTheme.type.caption, HoshinoTheme.colors.text2)
                }
            }
            HButton("保存配置", {
                run {
                    val value = profile.trim().ifEmpty { null }
                    if (value != null) McpPreview.request("wake-profile-check", JSONObject().put("profile", value))
                    withContext(Dispatchers.IO) { store.putSecret(server, McpPreview.WAKE_PROFILE, value) }
                    McpPreview.request("wake-profile-refresh", JSONObject().put("name", server))
                    "已保存。"
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = ready && !busy)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, operation) in listOf("唤醒" to "wake", "休眠" to "sleep")) {
                    HButton(label, {
                        run {
                            McpPreview.request(operation, JSONObject().put("name", server))
                            if (operation == "wake") "服务器已连接。" else "服务器已休眠。"
                        }
                    }, enabled = !busy)
                }
            }
            if (message.isNotEmpty()) Text(message)
        }
    }
}
