package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.Hook
import app.hoshino.harness.core.Skill
import app.hoshino.harness.core.WebhookRule
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.MarkdownText
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.settings.CollectToasts
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

// ================================================================ Skills

@Composable
fun SkillsScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val skills by vm.skills.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var viewing by remember { mutableStateOf<Skill?>(null) }
    var creating by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PageScaffold("Skills", onBack, actions = { IconBtn(HIcons.Plus, "新建 Skill", { creating = true }) }) {
        Text("Skill 是一份 SKILL.md：Agent 在相关任务中按需加载其中的说明与脚本。", style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(20.dp))
        if (skills.isEmpty()) EmptyState("暂无 Skills", icon = HIcons.Sparkle)
        else GroupCard {
            skills.forEachIndexed { i, s ->
                if (i > 0) Hairline()
                ListRow(
                    s.name, subtitle = s.description, onClick = { viewing = s },
                    trailing = {
                        Tag(s.source)
                        Spacer(Modifier.width(8.dp))
                        HSwitch(s.enabled, { on -> vm.run { setSkillEnabled(s.id, on) } })
                    },
                )
            }
        }
    }
    viewing?.let { s ->
        HSheet(onDismiss = { viewing = null }, title = "${s.name}/SKILL.md") {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().appChrome(HoshinoShapes.card, c.surface2).padding(14.dp)) {
                MarkdownText(s.content)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("# 说明\n\n1. ") }
        HSheet(onDismiss = { creating = false }, title = "新建 Skill") {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HTextField(name, { name = it }, label = "名称", placeholder = "release-notes", mono = true)
                HTextField(desc, { desc = it }, label = "描述", placeholder = "何时使用这个 Skill")
                HTextField(body, { body = it }, label = "SKILL.md 正文", singleLine = false, minLines = 6, mono = true)
                HButton("创建", {
                    val content = "---\nname: ${name.trim()}\ndescription: ${desc.trim()}\n---\n\n$body"
                    vm.run("已创建") { createSkill(name.trim(), desc.trim(), content) }
                    creating = false
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = name.isNotBlank())
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

// MCP 页面在 McpScreens.kt（m2.31）。

// ================================================================ Hooks / Webhook

@Composable
fun HooksScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val hooks by vm.hooks.collectAsStateWithLifecycle()
    val webhooks by vm.webhooks.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var tab by remember { mutableStateOf("Hooks") }
    var addHook by remember { mutableStateOf(false) }
    var addWebhook by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PageScaffold("Hooks / Webhook", onBack, actions = {
        IconBtn(HIcons.Plus, "添加", { if (tab == "Hooks") addHook = true else addWebhook = true })
    }) {
        Segmented(listOf("Hooks", "Webhook"), tab, { it }, { tab = it }, Modifier.fillMaxWidth().padding(16.dp))
        if (tab == "Hooks") {
            Text("兼容 Claude Code / Codex hooks：在工具调用前后、会话开始/结束时运行脚本。", style = t.caption, color = c.text2, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(12.dp))
            if (hooks.isEmpty()) EmptyState("暂无 Hooks", icon = HIcons.Link)
            else GroupCard {
                hooks.forEachIndexed { i, h ->
                    if (i > 0) Hairline()
                    ListRow(
                        "${h.event} · ${h.matcher}", subtitle = h.command,
                        trailing = {
                            Tag(h.compat)
                            Spacer(Modifier.width(8.dp))
                            HSwitch(h.enabled, { on -> vm.run { upsertHook(h.copy(enabled = on)) } })
                        },
                        onLongClick = { vm.run("已删除") { removeHook(h.id) } },
                    )
                }
            }
        } else {
            Text("事件发生时向 URL 发送 POST（运行完成、需要审批、定时任务结束等）。", style = t.caption, color = c.text2, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(12.dp))
            if (webhooks.isEmpty()) EmptyState("暂无 Webhook 规则", icon = HIcons.Link)
            else GroupCard {
                webhooks.forEachIndexed { i, w ->
                    if (i > 0) Hairline()
                    ListRow(
                        w.name, subtitle = "${w.events} → ${w.url}",
                        trailing = { HSwitch(w.enabled, { on -> vm.run { upsertWebhook(w.copy(enabled = on)) } }) },
                        onLongClick = { vm.run("已删除") { removeWebhook(w.id) } },
                    )
                }
            }
        }
        Text("长按条目可删除。", style = t.caption, color = c.text3, modifier = Modifier.padding(20.dp))
    }
    if (addHook) {
        var event by remember { mutableStateOf("PreToolUse") }
        var matcher by remember { mutableStateOf("bash") }
        var command by remember { mutableStateOf("") }
        var compat by remember { mutableStateOf("Claude") }
        HSheet(onDismiss = { addHook = false }, title = "添加 Hook") {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Segmented(listOf("PreToolUse", "PostToolUse", "SessionStart", "Stop"), event, { it }, { event = it }, Modifier.fillMaxWidth())
                HTextField(matcher, { matcher = it }, label = "匹配（工具名 / 正则）", mono = true)
                HTextField(command, { command = it }, label = "命令", placeholder = "~/.hoshino/hooks/guard.sh", mono = true)
                Segmented(listOf("Claude", "Codex"), compat, { "$it 兼容" }, { compat = it }, Modifier.fillMaxWidth())
                HButton("添加", {
                    vm.run("已添加") { upsertHook(Hook("h${System.currentTimeMillis()}", event, matcher, command, compat, true)) }
                    addHook = false
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = command.isNotBlank())
                Spacer(Modifier.height(4.dp))
            }
        }
    }
    if (addWebhook) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("https://") }
        var events by remember { mutableStateOf("turn.finished, approval.requested") }
        HSheet(onDismiss = { addWebhook = false }, title = "添加 Webhook 规则") {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HTextField(name, { name = it }, label = "名称", placeholder = "飞书通知")
                HTextField(url, { url = it }, label = "URL", mono = true)
                HTextField(events, { events = it }, label = "事件（逗号分隔）", mono = true)
                HButton("添加", {
                    vm.run("已添加") { upsertWebhook(WebhookRule("w${System.currentTimeMillis()}", name.trim(), url.trim(), events.trim(), true)) }
                    addWebhook = false
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = name.isNotBlank() && url.length > 8)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
