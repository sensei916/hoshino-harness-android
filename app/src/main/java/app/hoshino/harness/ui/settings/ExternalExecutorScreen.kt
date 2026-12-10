package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import kotlinx.coroutines.launch
import org.json.JSONObject

/** 设置页文案与输入检查（纯函数，单测覆盖）。 */
internal object ExecutorForm {
    fun addressProblem(value: String): String? {
        val v = value.trim()
        if (v.isEmpty()) return "请填写地址"
        if (Regex("^wss?://\\S+$").matches(v) || Regex("^/\\S+$").matches(v)) return null
        return "填写电脑上的 ws://地址:端口，或本机程序的完整路径（以 / 开头）"
    }
    fun hashProblem(value: String): String? =
        if (Regex("^(sha256[:=])?[0-9a-fA-F]{64}$").matches(value.trim())) null else "校验值应为 64 位十六进制（SHA-256）"
    fun urlProblem(value: String): String? {
        val v = value.trim()
        return if (v.startsWith("https://") || Regex("^http://(127\\.0\\.0\\.1|localhost)([:/].*)?$").matches(v)) null else "下载地址需要以 https:// 开头"
    }
    fun connectionLabel(status: JSONObject?): String = when {
        status == null -> "读取中…"
        status.optBoolean("connected") -> "已连接"
        status.optString("endpoint").isBlank() || status.isNull("endpoint") -> "未设置地址"
        else -> "未连接"
    }
}

@Composable
internal fun ExternalExecutorScreen(back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val client = Hoshino.client as? DshHarnessClient
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var address by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var hash by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    suspend fun call(action: String, body: JSONObject = JSONObject()): JSONObject =
        client?.executorControl(body.put("action", action)) ?: error("内核未连接")
    suspend fun refresh() {
        val s = call("status"); status = s
        if (address.isBlank() && !s.isNull("endpoint")) address = s.optString("endpoint")
    }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { block() } catch (e: Exception) { message = e.message ?: "操作失败" } finally { busy = false } }
    }
    LaunchedEffect(client) { runCatching { refresh() }.onFailure { message = it.message ?: "无法读取外部执行器状态" } }
    PageScaffold("外部执行器", back, subtitle = "可选：把任务交给你自己电脑或本机上运行的执行器") {
        GroupCard {
            ListRow("启用", subtitle = "默认关闭。打开后 AI 才能把任务交给外部执行器，执行器里的命令和改文件仍会先问你。", trailing = {
                HSettingsSwitch(status?.optBoolean("enabled") == true, { on -> run { call("enable", JSONObject().put("enabled", on)); refresh() } }, enabled = !busy && status != null)
            })
            ListRow("协议版本", value = status?.optString("protocol")?.ifBlank { null } ?: "—")
            ListRow("连接状态", value = ExecutorForm.connectionLabel(status))
        }
        SectionLabel("地址")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HTextField(address, { address = it }, Modifier.fillMaxWidth(), label = "执行器地址", placeholder = "ws://192.168.1.10:4500 或 /usr/local/bin/codex", mono = true,
                hint = ExecutorForm.addressProblem(address).takeIf { address.isNotBlank() })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("保存", { ExecutorForm.addressProblem(address)?.let { message = it } ?: run { call("configure", JSONObject().put("endpoint", address.trim())); refresh(); message = "已保存" } }, compact = true)
                HButton("测试连接", { run { message = "正在连接…"; val r = call("test"); message = "连接成功，用时 ${r.optLong("ms")} 毫秒"; refresh() } }, compact = true)
            }
        }
        SectionLabel("下载执行器（可选）")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListRow("Hoshino 不附带任何执行器程序。你可以填一个下载地址和它公布的 SHA-256，下载完校验一致才会启用；不一致会直接删除。")
            HTextField(url, { url = it }, Modifier.fillMaxWidth(), label = "下载地址", placeholder = "https://…", mono = true, hint = ExecutorForm.urlProblem(url).takeIf { url.isNotBlank() })
            HTextField(hash, { hash = it }, Modifier.fillMaxWidth(), label = "SHA-256 校验值", placeholder = "64 位十六进制", mono = true, hint = ExecutorForm.hashProblem(hash).takeIf { hash.isNotBlank() })
            HButton("下载并校验", {
                val problem = ExecutorForm.urlProblem(url) ?: ExecutorForm.hashProblem(hash)
                if (problem != null) message = problem
                else run { message = "正在下载…"; val r = call("download", JSONObject().put("url", url.trim()).put("sha256", hash.trim())); address = r.optString("path"); message = "校验通过，已启用下载的程序（${r.optLong("bytes") / 1024} KB）"; refresh() }
            }, compact = true)
        }
        if (message.isNotBlank()) GroupCard { ListRow(message) }
    }
}
