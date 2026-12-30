package app.hoshino.harness.ui.workbench

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.Provider
import app.hoshino.harness.phone.HoshinoNotificationService
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.relativeTime
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.LocalTrigger
import app.hoshino.harness.workbench.LocalTriggers
import app.hoshino.harness.workbench.TriggerKind
import app.hoshino.harness.workbench.triggerSessionId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalTriggersScreen(onBack: () -> Unit, onOpenSession: (String) -> Unit) {
    var macroPage by remember { mutableStateOf(false) }
    if (macroPage) { MacroStudioScreen { macroPage=false };return }
    val context = LocalContext.current
    val store = remember(context) { LocalTriggers.of(context) }
    val providers by Hoshino.client.providers.collectAsState()
    val revision by store.revision.collectAsState()
    val rules = remember(revision) { store.rules() }
    val runs = remember(revision) { store.runs().asReversed() }
    val scope = rememberCoroutineScope()
    val t = HoshinoTheme.type
    val c = HoshinoTheme.colors
    var edit by remember { mutableStateOf<LocalTrigger?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<LocalTrigger?>(null) }
    fun action(done: String? = null, operation: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(operation) }
                .onSuccess { if (done != null) toast(context, done) }
                .onFailure { toast(context, it.message ?: "无法更新触发器") }
        }
    }

    PageScaffold("设备事件触发器", onBack, actions = {
        IconBtn(HIcons.Plus, "新建触发器", {
            val model = Hoshino.client.routing.value.main
                ?: providers.firstOrNull { it.enabled && it.models.isNotEmpty() }?.let { ModelRef(it.id, it.models.first().id) }
                ?: ModelRef("", "")
            edit = LocalTrigger(model = model)
        })
    }) {
        Text(
            "事件触发后会在独立会话提交预设任务。需要批准的操作停下来等你。系统休眠时，电量和网络状态可能延后检查。",
            style = t.caption, color = c.text2, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
        GroupCard {
            ListRow("虚拟屏宏",subtitle="本机动作、断言和分支  ·  导入与导出",onClick={ macroPage=true })
        }
        if (rules.isEmpty()) EmptyState("还没有触发器", subtitle = "例如连上 Wi-Fi 后，提醒我整理工作区。", icon = HIcons.Clock)
        else GroupCard {
            rules.forEachIndexed { index, rule ->
                if (index > 0) Hairline()
                ListRow(
                    rule.name,
                    subtitle = criterion(rule),
                    onClick = { expanded = if (expanded == rule.id) null else rule.id },
                    trailing = { HSwitch(rule.enabled, { enabled -> action { store.save(rule.copy(enabled = enabled)) } }) },
                )
                if (expanded == rule.id) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (rule.workflowId.isBlank()) {
                            Text(rule.prompt, style = t.caption, color = c.text2)
                            Text(rule.model.modelId, style = t.footnote, color = c.text3)
                        } else Text("执行已保存的联动流程", style = t.caption, color = c.text2)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HButton("试跑", { action("已安排试跑") { store.trial(rule.id) } }, compact = true)
                            HButton("编辑", { edit = rule }, compact = true)
                            HButton("删除", { removing = rule }, compact = true, style = BtnStyle.DangerSoft)
                        }
                    }
                }
            }
        }
        if (runs.isNotEmpty()) {
            SectionLabel("提交记录")
            GroupCard {
                runs.take(30).forEachIndexed { index, run ->
                    if (index > 0) Hairline()
                    val label = when (run.status) {
                        "queued" -> "等待内核"
                        "retry" -> "等待重试"
                        "submitted" -> "已提交到会话"
                        "workflow" -> "已启动流程"
                        "cancelled" -> "已取消"
                        else -> "提交失败"
                    }
                    val open: (() -> Unit)? = if (run.status == "submitted") ({ onOpenSession(triggerSessionId(run.id)) }) else null
                    ListRow(
                        rules.firstOrNull { it.id == run.rule }?.name ?: "已删除的规则",
                        subtitle = listOf(relativeTime(run.at), run.detail).filter(String::isNotBlank).joinToString(" · "),
                        value = label,
                        showChevron = open != null,
                        onClick = open,
                    )
                }
            }
        }
    }
    edit?.let { rule -> TriggerEditor(store, providers, rule) { edit = null } }
    removing?.let { rule ->
        HDialog("删除这条触发器？", { removing = null }, confirmText = "删除", danger = true, onConfirm = {
            removing = null
            action { store.delete(rule.id) }
        }) { Text("已提交的会话仍可在历史记录里查看。") }
    }
}

private fun criterion(rule: LocalTrigger): String = when (rule.kind) {
    TriggerKind.Notice -> "${rule.appId} · ${rule.keyword}"
    TriggerKind.LowBattery -> "电量跌到 ${rule.percent}%"
    TriggerKind.Daily -> "每天 ${rule.time}"
    else -> rule.kind.label
}

@Composable
private fun TriggerEditor(store: LocalTriggers, providers: List<Provider>, initial: LocalTrigger, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = HoshinoTheme.type
    val c = HoshinoTheme.colors
    var rule by remember { mutableStateOf(initial) }
    var percent by remember { mutableStateOf(initial.percent.toString()) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var selectModel by remember { mutableStateOf(false) }
    var selectKind by remember { mutableStateOf(false) }
    var workflows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var selection by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    HSheet(close, title = if (initial.name.isBlank()) "新建触发器" else "编辑触发器") {
        Column(Modifier.padding(horizontal = 20.dp).heightIn(max = 580.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HTextField(rule.name, { rule = rule.copy(name = it) }, label = "名称")
            ListRow("触发条件", value = rule.kind.label, showChevron = true, onClick = { selectKind = true })
            when (rule.kind) {
                TriggerKind.Notice -> {
                    HTextField(rule.appId, { rule = rule.copy(appId = it) }, label = "应用包名", placeholder = "例如 com.tencent.mm")
                    HButton("从已安装应用选", {
                        scope.launch {
                            apps = withContext(Dispatchers.IO) {
                                val pm = context.packageManager
                                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }.sortedBy { it.second }
                            }
                        }
                    }, compact = true)
                    HTextField(rule.keyword, { rule = rule.copy(keyword = it) }, label = "通知包含关键词")
                    val granted = context.getSystemService(NotificationManager::class.java)
                        .isNotificationListenerAccessGranted(ComponentName(context, HoshinoNotificationService::class.java))
                    if (!granted) HButton("打开系统通知使用权", {
                        runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    }, compact = true)
                }
                TriggerKind.Daily -> HTextField(rule.time, { rule = rule.copy(time = it.take(5)) }, label = "本地时间", placeholder = "08:00")
                TriggerKind.LowBattery -> HTextField(percent, { percent = it }, label = "电量百分比", keyboardType = KeyboardType.Number)
                else -> Unit
            }
            ListRow("执行方式", value = if (rule.workflowId.isBlank()) "提交到对话" else "执行联动流程",
                showChevron = true, onClick = {
                    scope.launch {
                        val client = Hoshino.client as? DshHarnessClient
                        val list = runCatching { client?.control("workflows", JSONObject().put("op", "list"))?.optJSONArray("items") }.getOrNull()
                        if (list == null) error = "无法读取流程，请检查内核连接"
                        else workflows = (0 until list.length()).mapNotNull(list::optJSONObject)
                    }
                })
            if (rule.workflowId.isBlank()) {
                ListRow("运行模型", value = rule.model.modelId.ifBlank { "选择" }, showChevron = true, onClick = { selectModel = true })
                HTextField(rule.prompt, { rule = rule.copy(prompt = it) }, label = "触发后提交的任务", singleLine = false, minLines = 2)
            } else {
                HTextField(rule.workflowInput, { rule = rule.copy(workflowInput = it.take(24000)) },
                    label = "固定流程参数", placeholder = "{}", singleLine = false)
            }
            ListRow("保存后启用", trailing = { HSwitch(rule.enabled, { rule = rule.copy(enabled = it) }) })
            error?.let { Text(it, style = t.caption, color = c.danger) }
            HButton("保存规则", {
                saving = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val threshold = if (rule.kind == TriggerKind.LowBattery) percent.toIntOrNull() ?: error("请输入有效的电量阈值") else 20
                            store.save(rule.copy(percent = threshold))
                        }
                    }
                    saving = false
                    result.onSuccess { close() }.onFailure { error = it.message }
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !saving && rule.name.isNotBlank() && (rule.prompt.isNotBlank() || rule.workflowId.isNotBlank()))
        }
    }
    workflows?.let { rows -> HSheet({ workflows = null }, title = "触发后执行") {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            ListRow("提交预设任务到对话", onClick = {
                rule = rule.copy(workflowId = "", workflowRevision = "", workflowInput = "{}")
                workflows = null
            })
            rows.forEach { row ->
                ListRow(row.optString("title"), onClick = {
                    rule = rule.copy(workflowId = row.optString("id"), workflowRevision = row.optString("revision"), workflowInput = "{}")
                    workflows = null
                })
            }
        }
    } }
    if (selectKind) HSheet({ selectKind = false }, title = "触发条件") {
        GroupCard {
            TriggerKind.entries.forEachIndexed { index, kind ->
                if (index > 0) Hairline()
                ListRow(kind.label, onClick = { rule = rule.copy(kind = kind); selectKind = false })
            }
        }
    }
    if (selectModel) HSheet({ selectModel = false }, title = "选择运行模型") {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            val options = providers.filter { it.enabled }.flatMap { p -> p.models.map { Triple(p, it.id, it.displayName) } }
            if (options.isEmpty()) Text("请先在模型设置里配置供应商。", Modifier.padding(20.dp), style = t.caption)
            else GroupCard {
                options.forEachIndexed { index, (provider, id, label) ->
                    if (index > 0) Hairline()
                    ListRow(label, subtitle = provider.name, onClick = { rule = rule.copy(model = ModelRef(provider.id, id)); selectModel = false })
                }
            }
        }
    }
    apps?.let { available -> HSheet({ apps = null; selection = "" }, title = "选择应用") {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            HTextField(selection, { selection = it }, Modifier.padding(horizontal = 20.dp), label = "搜索名称或包名")
            GroupCard {
                available.filter { it.first.contains(selection, true) || it.second.contains(selection, true) }.forEachIndexed { index, (id, label) ->
                    if (index > 0) Hairline()
                    ListRow(label, subtitle = id, onClick = { rule = rule.copy(appId = id); apps = null; selection = "" })
                }
            }
        }
    } }
}
