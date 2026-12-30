package app.hoshino.harness.ui.extensions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.Plugin
import app.hoshino.harness.core.PluginCategory
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.TextInputDialog
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.settings.CollectToasts
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch

// ================================================================ 插件

@Composable
fun PluginsScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    val restart by vm.restartRequired.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<PluginCategory?>(null) }
    var gitDialog by remember { mutableStateOf(false) }
    var localDialog by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var configFor by remember { mutableStateOf<Plugin?>(null) }
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    CollectToasts(vm)
    val context = androidx.compose.ui.platform.LocalContext.current
    val zipPicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            installing = true
            scope.launch {
                val r = runCatching {
                    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "plugin.zip"
                    val file = java.io.File(context.cacheDir, "plugin-import-${System.currentTimeMillis()}.zip")
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { out -> val b = ByteArray(65536); var total = 0L; while (true) { val n = input.read(b); if (n < 0) break; total += n; check(total <= 128L * 1024 * 1024) { "ZIP 超过 128 MiB" }; out.write(b, 0, n) } } }
                    }
                    name to file
                }.fold({ (name, file) -> vm.client.installPluginFromZip(file, name) }, { Result.failure(it) })
                installing = false
                vm.toast(r.fold({ "已导入 ${it.name}" }, { it.message ?: "导入失败" }))
            }
        }
    }

    // m2.29：发现 / 已安装 两页；「已安装」里市场插件可更新/卸载，Git/本地 与内置组件分组（内置默认收起）。
    val updates by produceUpdates(vm)
    PageScaffold("插件", onBack, scrollable = false, actions = {
        var menu by remember { mutableStateOf(false) }
        GlassFlightDropdown(
            expanded = menu,
            onDismissRequest = { menu = false },
            anchor = { IconBtn(HIcons.Plus, "安装插件", { menu = true }) },
        ) {
            DropdownMenuItem(
                text = { GlassFlightStaticLabel("从 Git 安装", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Fork, size = 18.dp) },
                onClick = { menu = false; gitDialog = true },
            )
            DropdownMenuItem(
                text = { GlassFlightStaticLabel("从本地 ZIP 导入", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Archive, size = 18.dp) },
                onClick = {
                    menu = false
                    zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                },
            )
            DropdownMenuItem(
                text = { GlassFlightStaticLabel("本地链接", t.body, c.text) },
                leadingIcon = { HIcon(HIcons.Folder, size = 18.dp) },
                onClick = { menu = false; localDialog = true },
            )
        }
    }) {
        Segmented(listOf(0, 2, 1), tab, { when (it) { 0 -> "发现"; 2 -> "官方插件"; else -> if (updates > 0) "已安装 · $updates" else "已安装" } }, { tab = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp).fillMaxWidth())
        AnimatedVisibility(restart) {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).fillMaxWidth().hairlineCard(c.warning.copy(alpha = 0.08f), c.warning.copy(alpha = 0.4f)).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HIcon(HIcons.Warning, size = 18.dp, tint = c.warning)
                Spacer(Modifier.width(10.dp))
                Text("插件变更需要重启内核", style = t.caption, color = c.text, modifier = Modifier.weight(1f))
                HButton("重启内核", { vm.run("内核已重启") { restartKernel() } }, style = BtnStyle.Primary, compact = true)
            }
        }
        if (installing) Text("正在安装…", style = t.caption, color = c.accent, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        when (tab) {
            0 -> PluginMarketTab(vm)
            2 -> TuningMasterPanel(vm, Modifier.weight(1f).fillMaxWidth())
            else -> MarketInstalledTab(vm, onDiscover = { tab = 0 }, onConfig = { configFor = it })
        }
    }

    if (gitDialog) {
        TextInputDialog(
            title = "从 Git 安装",
            initial = "github:",
            placeholder = "github:owner/repo#ref",
            mono = true,
            hint = "例如 github:hoshino-harness/plugin-browser#v0.2.0",
            onDismiss = { gitDialog = false },
            onConfirm = { spec ->
                gitDialog = false
                installing = true
                scope.launch {
                    val r = vm.client.installPluginFromGit(spec)
                    installing = false
                    vm.toast(r.fold({ "已安装 ${it.name}" }, { it.message ?: "安装失败" }))
                }
            },
        )
    }
    if (localDialog) {
        TextInputDialog(
            title = "本地链接",
            initial = "",
            placeholder = "/storage/emulated/0/dev/my-plugin",
            mono = true,
            hint = "链接本地目录中的插件（开发模式）",
            onDismiss = { localDialog = false },
            onConfirm = { path ->
                localDialog = false
                scope.launch {
                    val r = vm.client.linkLocalPlugin(path)
                    vm.toast(r.fold({ "已链接 ${it.name}" }, { it.message ?: "链接失败" }))
                }
            },
        )
    }
    configFor?.let { p -> PluginConfigSheet(vm, p, onDismiss = { configFor = null }) }
}

/** 可更新数量（「已安装」页签上的角标）。 */
@Composable
private fun produceUpdates(vm: ConfigViewModel): androidx.compose.runtime.State<Int> {
    val plugins by vm.plugins.collectAsStateWithLifecycle()
    return androidx.compose.runtime.produceState(0, plugins.size) { value = runCatching { vm.client.market("installed").optInt("updates") }.getOrDefault(0) }
}

@Composable
private fun PluginConfigSheet(vm: ConfigViewModel, p: Plugin, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    if (text == null) {
        androidx.compose.runtime.LaunchedEffect(p.id) { text = vm.client.readPluginConfig(p.id) }
    }
    HSheet(onDismiss = onDismiss, title = "${p.name} · 配置") {
        Text("~/.hoshino/plugins/${p.pkg.substringAfterLast('/')}/config.json", style = HoshinoTheme.type.codeSmall, color = HoshinoTheme.colors.text3, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(8.dp))
        HTextField(text ?: "", { text = it }, Modifier.padding(horizontal = 16.dp), mono = true, singleLine = false, minLines = 8)
        Spacer(Modifier.height(12.dp))
        HButton("保存", {
            val v = text ?: ""
            scope.launch { vm.client.writePluginConfig(p.id, v); vm.toast("已保存，重启内核后生效") }
            onDismiss()
        }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = BtnStyle.Primary)
        Spacer(Modifier.height(8.dp))
    }
}
