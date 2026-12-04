package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun DeviceHealthScreen(back: () -> Unit, setup: () -> Unit) {
    val scope = rememberCoroutineScope()
    val client = Hoshino.client as? DshHarnessClient
    var report by remember { mutableStateOf<JSONObject?>(null) }
    var status by remember { mutableStateOf("正在检查…") }
    var busy by remember { mutableStateOf(false) }
    suspend fun inspect() {
        report = client?.m2Control("doctor") ?: error("内核未连接")
        status = ""
    }
    LaunchedEffect(client) { runCatching { inspect() }.onFailure { status = "无法读取内核状态。" } }
    PageScaffold("设备体检", back) {
        GroupCard {
            if (status.isNotBlank()) ListRow(status)
            report?.let { result ->
                val info = result.optJSONObject("device")
                val phone = info?.optJSONObject("phone")
                ListRow("内核", value = if (result.optString("kernel") == "ready") "已就绪" else "部分插件未启动")
                ListRow("系统通道", value = if (phone?.optBoolean("helper") == true) "已连接" else "查看设置",
                    showChevron = true, onClick = setup)
                ListRow("后台电池限制", subtitle = info?.optString("rom"), value =
                    if (info?.optBoolean("battery_exempt") == true) "已豁免" else "由系统管理")
                ListRow("近期崩溃", value = (info?.optInt("recent_crash_count") ?: 0).toString())
                ListRow("已配置连接器", value = (result.optJSONArray("connectors")?.length() ?: 0).toString())
                val servers = result.optJSONArray("mcp")
                if (servers != null) for (index in 0 until servers.length()) {
                    val server = servers.getJSONObject(index)
                    val label = when (server.optString("status")) {
                        "connected" -> "已连接"
                        "connecting" -> "连接中"
                        "needs-auth" -> "需要授权"
                        "disabled" -> "已停用"
                        "error" -> "连接失败"
                        else -> "空闲"
                    }
                    ListRow(server.getString("name"), subtitle = "MCP", value = label)
                }
            }
        }
        Row(Modifier.padding(16.dp)) {
            HButton("重新体检", {
                if (busy) return@HButton
                busy = true
                scope.launch {
                    try { inspect() } catch (_: Exception) { status = "无法读取内核状态。" }
                    finally { busy = false }
                }
            }, enabled = !busy)
            HButton("修复内核连接", {
                if (busy) return@HButton
                busy = true
                scope.launch {
                    try {
                        check(client != null && client.sessions.value.none { it.running }) { "请先暂停当前会话。" }
                        client.restartKernel()
                        status = "内核已请求重启，请稍后重新体检。"
                    } catch (_: Exception) { status = "无法重启内核。请先暂停运行中的会话。" }
                    finally { busy = false }
                }
            }, enabled = !busy)
        }
    }
}
