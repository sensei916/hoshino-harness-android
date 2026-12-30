package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun NetworkStudio(sid: String, revision: Int) {
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    var mode by remember(sid) { mutableIntStateOf(0) }
    var delay by remember(sid) { mutableStateOf("0") }
    var selected by remember(sid) { mutableIntStateOf(0) }
    var busy by remember(sid) { mutableStateOf(false) }
    var message by remember(sid) { mutableStateOf("") }
    var error by remember(sid) { mutableStateOf("") }
    var expanded by remember(sid) { mutableStateOf(false) }
    var endpoints by remember(sid) { mutableStateOf(emptyList<JSONObject>()) }
    var report by remember(sid) { mutableStateOf(JSONObject()) }
    val plans = listOf("ok", "429", "502", "503", "drop", "malformed")

    fun run(action: String, fields: JSONObject = JSONObject()) {
        if (busy) return
        busy = true
        error = ""
        message = ""
        scope.launch {
            try {
                val response = controlM4(sid, "netlab", fields.put("action", action))
                endpoints = (if (action == "status") response else
                    controlM4(sid, "netlab", JSONObject().put("action", "status"))).items("entries")
                val key = when (action) {
                    "mock", "listen" -> response.getString("id")
                    "report", "sample", "replay" -> fields.optString("id")
                    else -> report.optString("id")
                }
                report = when {
                    action == "report" -> response
                    endpoints.any { it.optString("id") == key } ->
                        controlM4(sid, "netlab", JSONObject().put("action", "report").put("id", key))
                    else -> JSONObject()
                }
                if (action == "sample" || action == "replay") {
                    message = when {
                        response.optBoolean("disconnected") -> "模拟连接已断开"
                        !response.optBoolean("valid", true) -> "已收到响应，JSON 格式异常"
                        else -> "模拟响应 " + response.optInt("status") + " · " + response.optInt("ms") + " ms"
                    }
                }
                if (action == "close") message = "已关闭 " + response.optInt("closed") + " 个调试端口"
                if (action == "mock" || action == "listen") expanded = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "操作失败。请检查本地会话、调试服务或端口有效期。" }
            finally { busy = false }
        }
    }
    LaunchedEffect(sid, revision) { run("status") }
    M4Card {
        M4Heading("接口模拟", HIcons.Terminal, "仅本机")
        M4Note("在本机开一个临时测试地址。只记录你主动发到这里的请求结构，30 分钟后自动关闭。")
        LabChoices(listOf("HTTP/1.1 · WS", "HTTP/2 · gRPC"), mode, !busy) { mode = it }
        LabChoices(listOf("正常", "429", "502", "503", "断线", "格式错误"), selected, !busy) { selected = it }
        HTextField(delay, { delay = it.filter(Char::isDigit).take(5) }, label = "模拟延迟（0–10000 毫秒）",
            keyboardType = KeyboardType.Number, modifier = Modifier.testTag("net-delay"))
        M4Action("启动模拟器", Modifier.fillMaxWidth().testTag("net-start"), HIcons.Server, active = true,
            enabled = !busy && (delay.toIntOrNull() ?: -1) in 0..10000) {
            val step = JSONObject().put("fault", plans[selected]).put("latencyMs", delay.toInt())
            run("mock", JSONObject().put("mode", if (mode == 0) "http1" else "h2").put("plan", JSONArray().put(step)))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = M4Mint)
        if (error.isNotBlank()) M4Note(error, tint = c.danger)
        if (message.isNotBlank()) M4Note(message, Modifier.testTag("net-reply"), M4Mint)
    }
    endpoints.forEach { row ->
        val key = row.getString("id")
        val active = report.optString("id") == key
        val isMock = row.optBoolean("mock")
        val label = if (isMock) "模拟服务" else "测试转发"
        M4Card {
            M4Heading(label, HIcons.Link, row.optInt("requests").toString() + " 次请求")
            LabCode(row.optString("origin"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                M4Action("记录", Modifier.weight(1f), active = active, enabled = !busy) {
                    run("report", JSONObject().put("id", key))
                }
                if (isMock) M4Action("发样本", Modifier.weight(1f).testTag("net-sample"), enabled = !busy) {
                    run("sample", JSONObject().put("id", key))
                }
                M4Action("关闭端口", Modifier.weight(1f).testTag("net-close"), enabled = !busy) {
                    run("close", JSONObject().put("id", key))
                }
            }
            if (isMock && endpoints.none { it.optString("target") == key }) {
                M4Action("为此模拟器添加转发入口", Modifier.fillMaxWidth(), enabled = !busy) {
                    run("listen", JSONObject().put("mock", key).put("mode", row.getString("mode")))
                }
            }
            if (active) {
                if (report.optInt("seen") == 0) M4Note("等待测试请求。")
                else {
                    val dst = endpoints.find { it.optBoolean("mock") && it.optString("mode") == row.optString("mode") &&
                        (isMock && it.optString("id") == key || !isMock && it.optString("id") == row.optString("target")) }
                    M4Note("保留 " + report.optInt("retained") + " 条结构记录 · 已省略原始内容")
                    report.items("records").asReversed().take(6).forEach { record ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                M4Note(record.optString("method") + "  " + record.optString("route"), tint = c.text)
                                M4Note(record.optString("protocol") + " · " + record.optInt("ms") + " ms")
                            }
                            M4Label(record.optInt("status").takeIf { it > 0 }?.toString() ?: "断线")
                            if (dst != null) {
                                Spacer(Modifier.width(6.dp))
                                M4Action("重放", enabled = !busy) {
                                    run("replay", JSONObject().put("id", key).put("n", record.getInt("n")).put("mock", dst.getString("id")))
                                }
                            }
                        }
                    }
                    M4Note("重放只向本会话的模拟服务发送合成样本。")
                    M4Action(if (expanded) "收起结构" else "OpenAPI 3.1 和 curl", Modifier.fillMaxWidth()) {
                        expanded = !expanded
                    }
                    if (expanded) {
                        LabCode(report.child("api").toString(2).take(5000))
                        M4Note("运行命令前把 PORT 设为本地测试端口。")
                        report.optJSONArray("curl").strings().take(4).forEach { LabCode(it) }
                    }
                }
            }
        }
    }
}
