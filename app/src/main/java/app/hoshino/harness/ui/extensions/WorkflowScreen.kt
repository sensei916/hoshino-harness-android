package app.hoshino.harness.ui.extensions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.M2Intents
import app.hoshino.harness.core.SharedTask
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.hoshino.harness.workbench.capped
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun WorkflowScreen(onBack: () -> Unit) {
    val client = Hoshino.client as? DshHarnessClient
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = HoshinoTheme.colors
    var listing by remember { mutableStateOf<JSONObject?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var editor by remember { mutableStateOf<String?>(null) }
    var removal by remember { mutableStateOf<JSONObject?>(null) }
    var runDialog by remember { mutableStateOf<JSONObject?>(null) }
    var runInput by remember { mutableStateOf("{}") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var exportText by remember { mutableStateOf<String?>(null) }

    suspend fun request(op: String, data: JSONObject = JSONObject()): JSONObject {
        val engine = client ?: error("内核还未连接")
        return engine.control("workflows", data.put("op", op))
    }

    fun action(name: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = name }
            finally { busy = false }
        }
    }

    val importWorkflow = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) action("无法读取流程文件") {
            editor = withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openInputStream(uri)).use { it.capped(24000).decodeToString() }
            }
        }
    }
    val exportWorkflow = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) { uri ->
        val contents = exportText
        exportText = null
        if (uri != null && contents != null) action("无法保存流程文件") {
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(contents.encodeToByteArray()) }
            }
            toast(context, "流程文件已保存")
        }
    }

    LaunchedEffect(revision) {
        try { listing = request("list"); message = "" }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "读不到流程，请确认内核已就绪后刷新。" }
    }
    val workflows = listing?.optJSONArray("items").rows()
    val runs = listing?.optJSONArray("runs").rows()
    val running = runs.any { it.optString("state") == "running" }
    LaunchedEffect(running, revision) {
        if (running) { delay(1000); revision++ }
    }
    PageScaffold("联动流程", onBack) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("串起已安装的 MCP 工具、虚拟屏和本地记录器。按顺序运行，出错就停，每步沿用会话权限。", style = HoshinoTheme.type.body, color = colors.text2)
            HButton("让助手创建", {
                M2Intents.pending.value = SharedTask(text = "请先听我说明要串联的工具和数据，给出逐步方案。我确认后再用 m3_workflow_save 保存。", newTask = true)
            }, style = BtnStyle.Primary, enabled = !busy)
            HButton("选择流程文件", { importWorkflow.launch(arrayOf("*/*")) }, enabled = !busy)
            HButton("粘贴流程", { editor = "" }, enabled = !busy)
            HButton("刷新", { revision++ }, enabled = !busy)
            if (message.isNotBlank()) Text(message, color = colors.danger, style = HoshinoTheme.type.caption)
        }
        if (workflows.isEmpty() && listing != null) EmptyState("还没有保存的流程")
        workflows.forEach { row ->
            val title = row.optString("title")
            val id = row.optString("id")
            val steps = row.optJSONArray("steps").rows()
            SectionLabel(title)
            GroupCard {
                steps.forEach { step -> ListRow(workflowToolName(step.optString("tool"))) }
                ListRow("运行流程", onClick = {
                    runInput = "{}"
                    runDialog = row
                }, showChevron = true)
                ListRow("用对话填写参数", onClick = {
                    M2Intents.pending.value = SharedTask(text = "请列出流程「$title」需要我填写的参数，确认后用 m3_workflow_run 运行 $id 一次。已完成的步骤不要重试。", newTask = true)
                }, showChevron = true)
                ListRow("编辑步骤", onClick = { editor = row.toString(2) })
                ListRow("复制 JSON", onClick = { copyToClipboard(context, row.toString(2)) })
                ListRow("导出 YAML", onClick = { action("无法导出流程") {
                    exportText = request("yaml", JSONObject().put("id", id)).getString("text")
                    exportWorkflow.launch("$id.yaml")
                } })
                if (runs.any { it.optString("id") == id && it.optString("state") == "completed" &&
                    it.optString("revision") == row.optString("revision") }) {
                    ListRow("保存为技能", onClick = { action("无法保存技能。该流程可能已有同名技能。") {
                        val skill = request("skill-request", JSONObject().put("id", id))
                        val saved = requireNotNull(client).control("create-skill", skill)
                        check(saved.optBoolean("ok"))
                        toast(context, "技能已保存")
                    } })
                }
                ListRow("移除流程", titleColor = colors.danger, onClick = { removal = row })
            }
        }
        if (runs.isNotEmpty()) {
            SectionLabel("最近运行")
            GroupCard {
                runs.take(15).forEach { row ->
                    val id = row.optString("id")
                    val state = when (row.optString("state")) {
                        "completed" -> "已完成"
                        "stopped" -> "已停止"
                        "cancelled" -> "已取消"
                        "interrupted" -> "上次运行中断"
                        else -> "正在执行"
                    }
                    ListRow(workflows.firstOrNull { it.optString("id") == id }?.optString("title") ?: "已删除的流程",
                        value = state, subtitle = "${row.optJSONArray("steps")?.length() ?: 0} 步有记录",
                        trailing = if (row.optBoolean("canCancel")) ({ HButton("停止", {
                            action("无法停止流程") { request("cancel", JSONObject().put("run", row.optString("run"))); revision++ }
                        }, compact = true) }) else null)
                }
            }
        }
    }
    runDialog?.let { row ->
        val keys = Regex("""\$\{input\.([a-zA-Z0-9_.-]+)\}""").findAll(row.optJSONArray("steps")?.toString().orEmpty())
            .map { it.groupValues[1] }.distinct().toList()
        HDialog("运行「${row.optString("title")}」？", onDismiss = { runDialog = null }, confirmText = "运行",
            confirmEnabled = !busy, onConfirm = {
                action("启动失败，请检查输入和内核连接。") {
                    val input = JSONObject(runInput)
                    request("run-direct", JSONObject().put("id", row.optString("id")).put("revision", row.optString("revision")).put("input", input))
                    runDialog = null
                    revision++
                }
            }) {
            if (keys.isNotEmpty()) {
                Text("需要填写 ${keys.joinToString("、")}", color = colors.text2)
                HTextField(runInput, { runInput = it.take(24000) }, placeholder = "参数 JSON", singleLine = false)
            }
            Text("开始后，每个步骤仍沿用工具审批。运行记录可在这里查看。", color = colors.text2)
            if (message.isNotBlank()) Text(message, color = colors.danger)
        }
    }
    editor?.let { value ->
        HDialog("流程文件", onDismiss = { editor = null }, confirmText = "保存",
            confirmEnabled = !busy && value.isNotBlank(), onConfirm = {
                action("保存失败，请核对编号、步骤和引用。") {
                    request("save", JSONObject().put("text", value))
                    editor = null
                    revision++
                }
            }) {
            HTextField(value, { editor = it.take(24000) }, placeholder = "粘贴 JSON 或 YAML", singleLine = false, minLines = 4)
            if (message.isNotBlank()) Text(message, color = colors.danger)
        }
    }
    removal?.let { row ->
        HDialog("移除「${row.optString("title")}」？", onDismiss = { removal = null }, confirmText = "移除", danger = true,
            onConfirm = {
                removal = null
                action("没能移除流程") { request("remove", JSONObject().put("id", row.optString("id"))); revision++ }
            }) { Text("现有运行记录会保留。") }
    }
}

private fun JSONArray?.rows(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

private fun workflowToolName(id: String): String = when (id) {
    "phone_observe", "phone_query", "phone_extract" -> "读取虚拟屏"
    "phone_do_steps", "phone_launch_app" -> "操作虚拟屏"
    "phone_device_status" -> "查看设备状态"
    "phone_view" -> "查看虚拟屏"
    "phone_intent" -> "打开系统草稿"
    "phone_data" -> "添加日历事件"
    "tracker_list", "tracker_read" -> "查看本地记录"
    "tracker_record" -> "写入本地记录"
    "mcp_resources" -> "读取 MCP 资源"
    else -> id.removePrefix("mcp__").replace("__", " · ").replace('_', ' ')
}
