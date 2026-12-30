package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.Plugin
import app.hoshino.harness.core.PluginSource
import app.hoshino.harness.market.MarketActivity
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- 已安装（有状态）
@Composable
fun ColumnScope.MarketInstalledTab(vm: ConfigViewModel, onDiscover: () -> Unit, onConfig: (Plugin) -> Unit) {
    val scope = rememberCoroutineScope()
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    val tasks by MarketActivity.tasks.collectAsStateWithLifecycle()
    var market by remember { mutableStateOf<List<InstalledPlugin>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(refresh, plugins.size, tasks.values.count { it.phase == MarketTask.Phase.Done }) {
        market = runCatching { MarketParse.installed(vm.client.market("installed")) }.getOrElse { emptyList() }
    }
    fun update(list: List<InstalledPlugin>) = scope.launch {
        var ok = 0; var fail: String? = null
        for (p in list) { val r = vm.client.installFromMarket(p.source ?: continue, p.name, null); if (r.isSuccess) ok++ else fail = "${p.title}：" + MarketText.splitError(r.exceptionOrNull()?.message).first }
        vm.toast(fail?.let { "已更新 $ok 个；$it" } ?: "已更新 $ok 个插件"); refresh++
    }
    MarketInstalledContent(
        market = market, plugins = plugins, tasks = tasks,
        onToggle = { id, on -> vm.run { setPluginEnabled(id, on) } },
        onUpdate = { update(listOf(it)) }, onUpdateAll = { update(market.orEmpty().filter { it.update }) },
        onRemove = { name, title -> remove = name to title }, onConfig = onConfig, onDiscover = onDiscover,
    )
    remove?.let { (name, title) ->
        HDialog("卸载「$title」？", onDismiss = { remove = null }, confirmText = "卸载", danger = true, onConfirm = {
            remove = null
            scope.launch {
                val isMarket = market.orEmpty().any { it.name == name }
                val r = if (isMarket) vm.client.uninstallFromMarket(name) else runCatching { vm.client.removePlugin(name) }
                vm.toast(r.fold({ "已卸载 $title" }, { it.message ?: "卸载失败" })); refresh++
            }
        }) { Text("会停用并删除插件文件。", style = HoshinoTheme.type.body, color = HoshinoTheme.colors.text2) }
    }
}

// ---------------------------------------------------------------- 已安装（无状态）
@Composable
fun ColumnScope.MarketInstalledContent(
    market: List<InstalledPlugin>?, plugins: List<Plugin>, tasks: Map<String, MarketTask>,
    onToggle: (String, Boolean) -> Unit = { _, _ -> }, onUpdate: (InstalledPlugin) -> Unit = {}, onUpdateAll: () -> Unit = {},
    onRemove: (String, String) -> Unit = { _, _ -> }, onConfig: (Plugin) -> Unit = {}, onDiscover: () -> Unit = {},
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var builtinOpen by rememberSaveable { mutableStateOf(false) }
    val marketIds = market.orEmpty().map { it.id }.toSet()
    val others = plugins.filter { it.source != PluginSource.BuiltIn && it.id !in marketIds }
    val builtins = plugins.filter { it.source == PluginSource.BuiltIn }
    val updates = market.orEmpty().filter { it.update }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (updates.isNotEmpty()) item(key = "updates") {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().appChrome(RoundedCornerShape(16.dp), c.fill).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${updates.size} 个插件可更新", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.text)
                    Text(updates.take(3).joinToString("、") { it.title } + if (updates.size > 3) " 等" else "", style = t.caption, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.height(32.dp).appChrome(HoshinoShapes.pill, c.accent, emphasized = true).clickable(onClick = onUpdateAll).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Text("全部更新", style = t.caption.copy(fontWeight = FontWeight.SemiBold), color = c.onAccent)
                }
            }
        }
        if (market == null) item(key = "loading") { repeat(3) { MarketSkeletonRow() } }
        else if (market.isEmpty() && others.isEmpty()) item(key = "empty") {
            Column(Modifier.fillMaxWidth().padding(top = 56.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(56.dp).appChrome(RoundedCornerShape(28.dp), c.fill), contentAlignment = Alignment.Center) { HIcon(HIcons.Plug, size = 24.dp, tint = c.text2) }
                Spacer(Modifier.height(12.dp))
                Text("还没有安装插件", style = t.title, color = c.text)
                Text("在「发现」里找找，或直接让 AI 帮你装。", style = t.caption, color = c.text3, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(14.dp))
                Box(Modifier.height(38.dp).appChrome(HoshinoShapes.pill, c.text, emphasized = true).clickable(onClick = onDiscover).padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                    Text("去发现", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.bg)
                }
            }
        }
        if (market?.isNotEmpty() == true) {
            item(key = "h-market") { MarketSectionTitle("来自插件市场") }
            itemsIndexed(market, key = { _, it -> "m:" + it.name }) { i, p ->
                if (i > 0) MarketDivider()
                val plugin = plugins.firstOrNull { it.id == p.id }
                InstalledRow(
                    icon = p.icon, title = p.title, subtitle = if (p.update) "v${p.version} → v${p.latest}" else listOfNotNull(p.version?.let { "v$it" }, p.author.ifBlank { null }).joinToString(" · "),
                    description = p.description, enabled = plugin?.enabled ?: true, task = tasks[p.name], update = p.update,
                    onToggle = plugin?.let { pl -> { on: Boolean -> onToggle(pl.id, on) } }, onUpdate = { onUpdate(p) },
                    onConfig = plugin?.let { pl -> { onConfig(pl) } }, onRemove = { onRemove(p.name, p.title) },
                )
            }
        }
        if (others.isNotEmpty()) {
            item(key = "h-other") { MarketSectionTitle("Git / 本地") }
            itemsIndexed(others, key = { _, it -> "o:" + it.id }) { i, p ->
                if (i > 0) MarketDivider()
                InstalledRow(p.icon(), p.name, listOf(p.source.label, p.version).joinToString(" · "), p.description, p.enabled, null, false,
                    onToggle = { on -> onToggle(p.id, on) }, onUpdate = {}, onConfig = { onConfig(p) }, onRemove = { onRemove(p.id, p.name) })
            }
        }
        if (builtins.isNotEmpty()) {
            item(key = "h-builtin") {
                MarketSectionTitle("内置组件") { MarketLink(if (builtinOpen) "收起" else "${builtins.size} 个 · 展开", { builtinOpen = !builtinOpen }, color = c.text3) }
            }
            if (builtinOpen) itemsIndexed(builtins, key = { _, it -> "b:" + it.id }) { i, p ->
                if (i > 0) MarketDivider(start = 20.dp)
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = t.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${p.pkg} · ${p.version}", style = t.footnote, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

internal fun Plugin.icon() = ""

@Composable
private fun InstalledRow(
    icon: String, title: String, subtitle: String, description: String, enabled: Boolean, task: MarketTask?, update: Boolean,
    onToggle: ((Boolean) -> Unit)?, onUpdate: () -> Unit, onConfig: (() -> Unit)?, onRemove: () -> Unit,
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        MarketIcon(icon, title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) c.text else c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = t.footnote, color = if (update) c.accent else c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank()) Text(description, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val running = task != null && task.phase !in setOf(MarketTask.Phase.Done, MarketTask.Phase.Failed)
        if (running) { MarketRing(task?.fraction); Spacer(Modifier.width(8.dp)) }
        if (onToggle != null) HSwitch(enabled, onToggle)
        GlassFlightDropdown(
            expanded = menu,
            onDismissRequest = { menu = false },
            anchor = { IconBtn(HIcons.More, "更多", { menu = true }, tint = c.text3) },
        ) {
            if (update) DropdownMenuItem(
                text = { GlassFlightStaticLabel("更新", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Download, size = 18.dp) },
                onClick = { menu = false; onUpdate() },
            )
            if (onConfig != null) DropdownMenuItem(
                text = { GlassFlightStaticLabel("配置文件", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.File, size = 18.dp) },
                onClick = { menu = false; onConfig() },
            )
            DropdownMenuItem(
                text = { GlassFlightStaticLabel("卸载", t.body, c.danger) },
                leadingIcon = { HIcon(HIcons.Trash, size = 18.dp, tint = c.danger) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}
