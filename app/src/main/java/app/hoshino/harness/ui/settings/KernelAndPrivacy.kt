package app.hoshino.harness.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.ui.ConfigViewModel
import androidx.compose.foundation.layout.size
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

@Composable
fun KernelScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val kernel by vm.kernel.collectAsStateWithLifecycle()
    val restart by vm.restartRequired.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var logs by remember { mutableStateOf<List<String>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf<List<String>?>(null) }
    var restore by remember { mutableStateOf<String?>(null) }
    CollectToasts(vm)
    PageScaffold("内核", onBack) {
        SectionLabel("dsh 内核 · headless")
        GroupCard {
            ListRow("dsh 版本", value = kernel.dshVersion, trailing = { Tag("已锁定") })
            Hairline()
            ListRow("Node 运行时", value = kernel.nodeVersion)
            Hairline()
            ListRow("状态", trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (label, tone) = kernelStatusLabel(kernel.running, kernel.phase)
                    StatusDot(when (tone) { 0 -> c.success; 1 -> c.warning; 2 -> c.danger; else -> c.text3 }, size = 6.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(label, style = HoshinoTheme.type.caption, color = c.text2)
                }
            })
            Hairline()
            ListRow("沙箱", value = kernel.sandbox)
        }
        if (restart) {
            Text("插件或配置已变更，需要重启内核才能生效。", style = HoshinoTheme.type.caption, color = c.warning, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }
        KernelStartupSection(vm.client as? app.hoshino.harness.core.DshHarnessClient)
        Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HButton("重启内核", { confirm = true }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, icon = HIcons.Refresh)
            HButton("查看日志", { vm.run { logs = kernelLogs() } }, Modifier.fillMaxWidth(), style = BtnStyle.Secondary, icon = HIcons.ListIcon)
            HButton("配置快照与回滚", {vm.run{snapshots=configurationSnapshots()}},Modifier.fillMaxWidth(),style=BtnStyle.Secondary,icon=HIcons.Refresh,enabled=vm.client.configurationRollbackSupported)
        }
    }
    if (confirm) {
        HDialog("重启内核？", onDismiss = { confirm = false }, confirmText = "重启", onConfirm = { confirm = false; vm.run("内核已重启") { restartKernel() } }) {
            Text("正在运行的会话会被中断。", style = HoshinoTheme.type.body, color = c.text2)
        }
    }
    logs?.let { l ->
        HSheet(onDismiss = { logs = null }, title = "内核日志") {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(HoshinoShapes.card).background(c.surface2).padding(12.dp)) {
                l.forEach { Text(it, style = HoshinoTheme.type.codeSmall, color = c.text) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    snapshots?.let{items->
        HSheet(onDismiss={snapshots=null},title="配置快照（最近 20 份）") {
            Text("恢复公开配置、用户插件、技能与 UI 覆盖。会话和凭据独立保存。",style=HoshinoTheme.type.caption,color=c.text3,modifier=Modifier.padding(16.dp))
            Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
                if(items.isEmpty())Text("尚无配置快照",style=HoshinoTheme.type.body,color=c.text2,modifier=Modifier.padding(20.dp))
                items.forEach{id->ListRow("恢复此快照",subtitle=id,onClick={restore=id;snapshots=null});Hairline()}
            }
        }
    }
    restore?.let{id->
        HDialog("恢复配置快照？",onDismiss={restore=null},confirmText="恢复",danger=true,onConfirm={restore=null;vm.run("配置快照已恢复"){rollbackConfiguration(id)}}) {
            Text("将以所选快照恢复配置及用户扩展：$id",style=HoshinoTheme.type.body,color=c.text2)
        }
    }
}

@Composable
fun DataPrivacyScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var confirmClear by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PageScaffold("数据与隐私", onBack) {
        SectionLabel("存储")
        GroupCard {
            ListRow("会话存储位置", subtitle = "/data/data/app.hoshino.harness/files/dsh/sessions.db")
            Hairline()
            ListRow("会话数", value = "${sessions.size}")
        }
        SectionLabel("导出与清除")
        GroupCard {
            ListRow("导出全部会话", icon = HIcons.Download, onClick = { vm.toast("已导出到 /storage/emulated/0/Download/Hoshino/all-sessions.zip（模拟）") })
            Hairline()
            ListRow("清除全部数据", icon = HIcons.Trash, titleColor = c.danger, onClick = { confirmClear = true })
        }
        Text(
            "Hoshino Harness 不收集任何遥测。模型请求只发往你配置的供应商，API Key 保存在 Android Keystore，仅存于本机。",
            style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(20.dp),
        )
    }
    if (confirmClear) {
        HDialog("清除全部数据？", onDismiss = { confirmClear = false }, confirmText = "清除", danger = true, onConfirm = {
            confirmClear = false
            vm.run("已清除（模拟）") { this.sessions.value.forEach { deleteSession(it.id) } }
        }) {
            Text("将删除所有会话、轨迹、供应商与凭据，且无法恢复。", style = HoshinoTheme.type.body, color = c.text2)
        }
    }
}

@Composable
fun CredentialsScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val mcp by vm.mcpServers.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    CollectToasts(vm)
    PageScaffold("凭据管理", onBack) {
        Text("所有凭据经 Android Keystore 加密，仅保存在本机。", style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(20.dp))
        SectionLabel("模型供应商 API Key")
        if (providers.isEmpty()) {
            Text("暂无", style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
        } else GroupCard {
            providers.forEachIndexed { i, p ->
                if (i > 0) Hairline()
                ListRow(
                    p.name, subtitle = if (p.apiKey.isBlank()) "未设置" else "••••" + p.apiKey.takeLast(4), icon = HIcons.Key,
                    trailing = {
                        HButton("清除", { vm.run("已清除 ${p.name} 的 Key") { upsertProvider(p.copy(apiKey = "")) } }, style = BtnStyle.Ghost, compact = true)
                    },
                )
            }
        }
        SectionLabel("MCP Token / 环境变量")
        GroupCard {
            mcp.forEachIndexed { i, m ->
                if (i > 0) Hairline()
                ListRow(m.name, subtitle = m.env.ifBlank { "无" }, icon = HIcons.Server)
            }
        }
    }
}

@Composable
fun FeedbackScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val c = HoshinoTheme.colors
    var text by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf(true) }
    var kind by remember { mutableStateOf("问题") }
    CollectToasts(vm)
    PageScaffold("反馈", onBack, subtitle = "/feedback") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Segmented(listOf("问题", "建议", "其他"), kind, { it }, { kind = it }, Modifier.fillMaxWidth())
            HTextField(text, { text = it }, label = "描述", placeholder = "发生了什么？期望是什么？", singleLine = false, minLines = 6)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("附带内核日志", style = HoshinoTheme.type.body, color = c.text)
                    Text("不包含 API Key 与会话内容", style = HoshinoTheme.type.caption, color = c.text3)
                }
                HSettingsSwitch(logs, { logs = it })
            }
            HButton("提交", { vm.toast("感谢反馈（模拟提交）"); text = ""; onBack() }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = text.isNotBlank())
        }
    }
}
