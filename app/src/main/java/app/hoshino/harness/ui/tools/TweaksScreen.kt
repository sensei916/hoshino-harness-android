package app.hoshino.harness.ui.tools

import app.hoshino.harness.ui.appGlassOnly
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One installed (or kept-after-uninstall) app as the toolbox shows it. */
data class TweakApp(
    val pkg: String, val label: String, val system: Boolean, val frozen: Boolean, val suspended: Boolean,
    val installed: Boolean,
)

internal enum class AppFilter(val label: String) { User("用户应用"), System("系统应用"), Frozen("已冻结"), Removed("已卸载"), Auto("自动冻结") }
private enum class Tab(val label: String) { Apps("应用管理"), System("系统调节") }

/**
 * m2.14 玩机工具箱：冻结 / 解冻、挂起、禁止后台、强制停止、清缓存 / 数据、卸载与恢复系统应用、批量操作、
 * 自动冻结列表（锁屏自动冻结、一键冻结、下拉快捷开关），以及动画速度、DPI、显示触摸点等系统调节。
 * 全部走 shell 权限（Shizuku 或内置无线调试助手），不需要 root；关键系统组件一律拒绝。
 */
@Composable
fun TweaksScreen(onBack: () -> Unit, onSetup: () -> Unit) {
    val context = LocalContext.current
    var auditPackage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    auditPackage?.let { pkg ->
        androidx.activity.compose.BackHandler { auditPackage = null }
        DeviceSecurityAuditScreen(pkg) { auditPackage = null }
        return
    }
    val c = HoshinoTheme.colors
    val scope = rememberCoroutineScope()
    val channel by PhoneServices.of(context).channel.collectAsState()
    val auto = remember { AutoFreeze.of(context) }
    val autoList by auto.list.collectAsState()
    val autoScreenOff by auto.onScreenOff.collectAsState()
    var tab by remember { mutableStateOf(Tab.Apps) }
    var filter by remember { mutableStateOf(AppFilter.User) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<TweakApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var sheetApp by remember { mutableStateOf<TweakApp?>(null) }
    var confirm by remember { mutableStateOf<Pair<AppTweaks.Action, List<TweakApp>>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var importText by remember { mutableStateOf<String?>(null) }
    var batchBusy by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var manageAccess by remember { mutableStateOf<TweakApp?>(null) }
    var showFirewall by remember { mutableStateOf(false) }
    var componentPackage by remember { mutableStateOf<String?>(null) }
    var hasSnapshot by remember { mutableStateOf(PackageBatch.hasSnapshot(context)) }
    var exportPackage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val pkg = exportPackage
        exportPackage = null
        if (pkg != null && destination != null) scope.launch {
            try {
                val files = withContext(Dispatchers.IO) { PackageBackup.files(context, pkg) }
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(destination, "w")).use { PackageBackup.write(files, it) }
                }
                message = "安装包已备份"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "备份写入失败，请检查目标位置和剩余空间" }
        }
    }
    val ready = channel.name != "None"
    val launcher = remember { context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName }
    val ime = remember { Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/') }

    LaunchedEffect(reload) {
        loading = true
        apps = withContext(Dispatchers.IO) { loadApps(context) }
        loading = false
    }

    fun runOn(action: AppTweaks.Action, targets: List<TweakApp>) {
        if (batchBusy) return
        scope.launch {
            if (targets.size > 1 && PackageBatch.isReversible(action)) {
                batchBusy = true
                try {
                    val targetsById = targets.associateBy { it.pkg }
                    val results = PackageBatch.run(context, action, targets.map { it.pkg }) { pkg ->
                        AppTweaks.check(AppTweaks.Action.Freeze, pkg, context.packageName,
                            targetsById.getValue(pkg).system, launcher, ime) !is AppTweaks.Verdict.Refused
                    }
                    val problems = results.filterNot { it.second.ok }
                    message = "${action.done} ${results.size - problems.size} 个" +
                        problems.takeIf { it.isNotEmpty() }?.let { failures ->
                            "\n失败 ${failures.size} 个：${failures.map { it.second.output }.distinct().take(5).joinToString("；")}"
                        }.orEmpty()
                    selected = emptySet()
                    reload++
                } finally {
                    batchBusy = false
                    hasSnapshot = PackageBatch.hasSnapshot(context)
                }
                return@launch
            }
            var ok = 0; val failed = mutableListOf<String>(); val notes = mutableSetOf<String>()
            for (a in targets) {
                when (val v = AppTweaks.check(action, a.pkg, context.packageName, a.system, launcher, ime)) {
                    is AppTweaks.Verdict.Refused -> { failed += "${a.label}：${v.reason}"; continue }
                    else -> Unit
                }
                val r = TweaksRunner.act(context, action, a.pkg)
                if (r.ok) { ok++; if (r.output.contains("自动改用")) notes += r.output.substringAfter("（").removeSuffix("）") }
                else failed += "${a.label}：${r.output.lines().lastOrNull { it.isNotBlank() }?.take(120) ?: "失败"}"
            }
            message = buildString {
                if (ok > 0) append("${action.done} $ok 个")
                notes.forEach { append("（$it）") }
                if (failed.isNotEmpty()) { if (isNotEmpty()) append("；"); append("失败 ${failed.size} 个\n" + failed.take(5).joinToString("\n")) }
            }
            selected = emptySet(); reload++
        }
    }

    fun request(action: AppTweaks.Action, targets: List<TweakApp>) {
        val warn = targets.any { AppTweaks.check(action, it.pkg, context.packageName, it.system, launcher, ime) is AppTweaks.Verdict.Warn }
        if (batchBusy) return
        if (action.confirm != null || warn || targets.size > 1) confirm = action to targets else runOn(action, targets)
    }

    PageScaffold("玩机工具箱", onBack, subtitle = if (ready) "通道：${channel.name}（shell 权限，免 root）" else "系统通道未就绪", scrollable = false, actions = {
        Box(Modifier.appGlassOnly(app.hoshino.harness.ui.theme.HoshinoShapes.pill).clickable { reload++ }.padding(12.dp)) { Text("刷新", color = c.accent, style = HoshinoTheme.type.caption) }
    }) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Segmented(Tab.entries, tab, { it.label }, { tab = it }, Modifier.fillMaxWidth())
        }
        if (!ready) GroupCard(Modifier.padding(horizontal = 16.dp)) {
            ListRow("需要先连上系统通道", subtitle = "玩机操作要用 Shizuku 或内置无线调试助手（只需配对一次，免 root）", icon = HIcons.Warning, showChevron = true, onClick = onSetup)
        }
        message?.let { m ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(m, style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.weight(1f))
                Text("知道了", color = c.accent, style = HoshinoTheme.type.caption, modifier = Modifier.appGlassOnly(app.hoshino.harness.ui.theme.HoshinoShapes.pill).clickable { message = null }.padding(8.dp))
            }
        }
        when (tab) {
            Tab.Apps -> {
                ListRow("本机体检", subtitle = "查看补丁、单个应用权限和配置标记，无需系统通道", icon = HIcons.Shield,
                    showChevron = true, onClick = { auditPackage = context.packageName })
                PackageInspectionRow()
                ListRow("本地应用防火墙", subtitle = "按应用拦截 Wi-Fi、蜂窝数据或息屏流量", icon = HIcons.Shield,
                    showChevron = true, onClick = { showFirewall = true })
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppFilter.entries.forEach { f ->
                        val n = apps.count { matches(it, f, autoList) }
                        Pill("${f.label} $n", selected = f == filter, onClick = { filter = f; selected = emptySet() })
                    }
                }
                HTextField(query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), placeholder = "搜索名称或包名", leading = HIcons.Search)
                val shown = apps.filter { matches(it, filter, autoList) && (query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)) }
                if (hasSnapshot) {
                    GroupCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ListRow("恢复上次批量更改", icon = HIcons.Clock, showChevron = ready && !batchBusy,
                            onClick = { if (ready && !batchBusy) confirmRestore = true })
                    }
                }
                if (selected.isNotEmpty()) {
                    val targets = apps.filter { it.pkg in selected }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${selected.size}", style = HoshinoTheme.type.caption, color = c.text2)
                        HButton("冻结", { request(AppTweaks.Action.Freeze, targets) }, compact = true, enabled = ready)
                        HButton("解冻", { request(AppTweaks.Action.Unfreeze, targets) }, compact = true, enabled = ready)
                        HButton("禁止后台", { request(AppTweaks.Action.RestrictBackground, targets) }, compact = true, enabled = ready)
                        HButton("强制停止", { request(AppTweaks.Action.ForceStop, targets) }, compact = true, enabled = ready)
                        HButton("加入自动冻结", { targets.forEach { auto.toggle(it.pkg, true) }; message = "已加入自动冻结 ${targets.size} 个"; selected = emptySet() }, compact = true)
                        HButton("取消选择", { selected = emptySet() }, style = BtnStyle.Ghost, compact = true)
                    }
                }
                if (filter == AppFilter.Auto) {
                    GroupCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ListRow("锁屏后自动冻结", subtitle = "关屏时把列表里的应用全部冻结，打开时用「解冻并打开」", trailing = { HSwitch(autoScreenOff, { auto.setOnScreenOff(it) }) })
                        Hairline()
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HButton("一键冻结全部", { scope.launch { val (ok, bad) = auto.freezeAll(); message = "冻结 $ok 个" + if (bad > 0) "，失败 $bad 个" else ""; reload++ } }, style = BtnStyle.Primary, compact = true, enabled = ready && autoList.isNotEmpty())
                            HButton("导出列表", { copyToClipboard(context, auto.export()); message = "已复制 ${autoList.size} 个包名" }, compact = true)
                            HButton("导入", { importText = "" }, compact = true)
                        }
                    }
                }
                if (loading) EmptyState("正在读取应用列表…")
                else if (shown.isEmpty()) EmptyState(if (filter == AppFilter.Auto) "还没有自动冻结的应用：在列表里长按多选，或点开应用加入" else "没有符合的应用")
                else LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.pkg }) { a ->
                        AppRow(a, a.pkg in selected, a.pkg in autoList, onClick = {
                            if (selected.isNotEmpty()) selected = if (a.pkg in selected) selected - a.pkg else selected + a.pkg else sheetApp = a
                        }, onLongClick = { selected = if (a.pkg in selected) selected - a.pkg else selected + a.pkg })
                    }
                }
            }
            Tab.System -> SystemTweaks(ready) { msg -> message = msg }
        }
    }

    sheetApp?.let { a ->
        HSheet(onDismiss = { sheetApp = null }, title = a.label) {
            Text(a.pkg, style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
            val verdictFreeze = AppTweaks.check(AppTweaks.Action.Freeze, a.pkg, context.packageName, a.system, launcher, ime)
            if (verdictFreeze is AppTweaks.Verdict.Refused) Text(verdictFreeze.reason, style = HoshinoTheme.type.caption, color = c.warning, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val actions = buildList {
                    if (!a.installed) add(AppTweaks.Action.Reinstall)
                    else {
                        add(if (a.frozen || a.suspended) AppTweaks.Action.Unfreeze else AppTweaks.Action.Freeze)
                        add(if (a.suspended) AppTweaks.Action.Unsuspend else AppTweaks.Action.Suspend)
                        addAll(listOf(AppTweaks.Action.ForceStop, AppTweaks.Action.RestrictBackground, AppTweaks.Action.AllowBackground, AppTweaks.Action.RevokeNotifications, AppTweaks.Action.ClearCache, AppTweaks.Action.ClearData, AppTweaks.Action.UninstallKeep))
                    }
                }
                if (a.installed) ListRow(if (a.frozen) "解冻并打开" else "打开", icon = HIcons.Play, onClick = {
                    sheetApp = null
                    scope.launch { AppTweaks.launchCommand(a.pkg)?.let { cmd -> val r = TweaksRunner.run(context, cmd); if (!r.ok) message = "打开失败：${r.output.take(80)}"; reload++ } }
                })
                if (a.installed) ListRow("备份安装包", icon = HIcons.Download, onClick = {
                    sheetApp = null
                    scope.launch {
                        val files = withContext(Dispatchers.IO) { runCatching { PackageBackup.files(context, a.pkg) }.getOrNull() }
                        if (files == null) message = "系统未提供当前应用的安装包"
                        else {
                            exportPackage = a.pkg
                            saveBackup.launch(PackageBackup.name(a.pkg, files.size > 1))
                        }
                    }
                })
                ListRow(if (a.pkg in autoList) "移出自动冻结" else "加入自动冻结", icon = HIcons.Clock, onClick = { auto.toggle(a.pkg, a.pkg !in autoList); sheetApp = null })
                if (ready && a.installed && verdictFreeze !is AppTweaks.Verdict.Refused) {
                    ListRow("应用权限与电池优化", icon = HIcons.Shield, showChevron = true, onClick = {
                        sheetApp = null
                        manageAccess = a
                    })
                }
                if (a.installed) ListRow("只读权限预览", subtitle = "无需系统通道；回到此页重新读取", icon = HIcons.Shield, showChevron = true, onClick = {
                    sheetApp = null
                    auditPackage = a.pkg
                })
                if (a.installed) ListRow("组件和安全检查", icon = HIcons.Shield, showChevron = true, onClick = {
                    componentPackage = a.pkg
                    sheetApp = null
                })
                ListRow("系统应用信息", icon = HIcons.Info, onClick = {
                    sheetApp = null
                    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${a.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                })
                Hairline()
                actions.forEach { act ->
                    val v = AppTweaks.check(act, a.pkg, context.packageName, a.system, launcher, ime)
                    ListRow(act.label, titleColor = if (act.danger) c.danger else c.text, subtitle = (v as? AppTweaks.Verdict.Refused)?.reason,
                        onClick = if (!ready || v is AppTweaks.Verdict.Refused) null else ({ sheetApp = null; request(act, listOf(a)) }))
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }

    if (showFirewall) LocalFirewallSheet { showFirewall = false }
    componentPackage?.let { ComponentControlsSheet(it) { componentPackage = null } }
    manageAccess?.let { app -> PackageAccessSheet(app, { manageAccess = null }) }
    if (confirmRestore) HDialog("恢复上次批量更改？", onDismiss = { confirmRestore = false }, confirmText = "恢复", onConfirm = {
        confirmRestore = false
        batchBusy = true
        scope.launch {
            try {
                val result = PackageBatch.restore(context) { pkg ->
                    AppTweaks.check(AppTweaks.Action.Freeze, pkg, context.packageName, false, launcher, ime) !is AppTweaks.Verdict.Refused
                }
                message = result.output
                reload++
            } finally {
                batchBusy = false
                hasSnapshot = PackageBatch.hasSnapshot(context)
            }
        }
    }) {
        Text("将应用状态恢复为本机记录的批量修改前状态。", style = HoshinoTheme.type.caption, color = c.text2)
    }
    confirm?.let { (action, targets) ->
        val warns = targets.mapNotNull { (AppTweaks.check(action, it.pkg, context.packageName, it.system, launcher, ime) as? AppTweaks.Verdict.Warn)?.reason }.distinct()
        HDialog("${action.label} ${targets.size} 个应用？", onDismiss = { confirm = null }, confirmText = action.label, danger = action.danger || warns.isNotEmpty(), onConfirm = { confirm = null; runOn(action, targets) }) {
            Text(targets.take(8).joinToString("、") { it.label } + if (targets.size > 8) " 等" else "", style = HoshinoTheme.type.body, color = c.text)
            val snapshotNote = if (targets.size > 1 && PackageBatch.isReversible(action)) {
                if (hasSnapshot) "本次还原点将替换上一份。" else "修改前会保存本机还原点。"
            } else null
            (listOfNotNull(action.confirm, snapshotNote) + warns).forEach { Text(it, style = HoshinoTheme.type.caption, color = c.warning, modifier = Modifier.padding(top = 6.dp)) }
        }
    }

    importText?.let { t ->
        HDialog("导入自动冻结列表", onDismiss = { importText = null }, confirmText = "导入", onConfirm = {
            val pkgs = t.split(Regex("[\\s,;]+")).filter(AppTweaks::validPackage)
            auto.replace(autoList + pkgs); message = "已导入 ${pkgs.size} 个"; importText = null
        }) { HTextField(t, { importText = it }, placeholder = "每行一个包名", singleLine = false, minLines = 4, mono = true) }
    }
}
