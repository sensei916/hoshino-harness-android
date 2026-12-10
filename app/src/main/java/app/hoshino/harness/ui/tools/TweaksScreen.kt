package app.hoshino.harness.ui.tools

import app.hoshino.harness.ui.appGlassOnly
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.hoshino.harness.phone.AppTweaks
import app.hoshino.harness.phone.AutoFreeze
import app.hoshino.harness.phone.PackageBatch
import app.hoshino.harness.phone.PackageBackup
import app.hoshino.harness.phone.PackageAccess
import app.hoshino.harness.phone.RomFamily
import kotlin.math.roundToInt
import app.hoshino.harness.phone.TweaksRunner
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCheckbox
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.Pill
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.copyToClipboard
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

private enum class AppFilter(val label: String) { User("用户应用"), System("系统应用"), Frozen("已冻结"), Removed("已卸载"), Auto("自动冻结") }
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

private fun matches(a: TweakApp, f: AppFilter, auto: List<String>) = when (f) {
    AppFilter.User -> a.installed && !a.system
    AppFilter.System -> a.installed && a.system
    AppFilter.Frozen -> a.installed && (a.frozen || a.suspended)
    AppFilter.Removed -> !a.installed
    AppFilter.Auto -> a.pkg in auto
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AppRow(a: TweakApp, checked: Boolean, auto: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = HoshinoTheme.colors
    Row(
        Modifier.fillMaxWidth().appGlassOnly(app.hoshino.harness.ui.theme.HoshinoShapes.card).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked) { HCheckbox(true, { onLongClick() }); Spacer(Modifier.width(8.dp)) }
        val context = LocalContext.current
        val icon by androidx.compose.runtime.produceState<ImageBitmap?>(null, a.pkg) { value = withContext(Dispatchers.IO) { loadIcon(context, a.pkg) } }
        icon?.let { Image(it, null, Modifier.size(36.dp), alpha = if (a.frozen || a.suspended || !a.installed) 0.4f else 1f) }
            ?: Box(Modifier.size(36.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.label, style = HoshinoTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(a.pkg, style = HoshinoTheme.type.caption, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (a.frozen) Tag("已冻结", color = c.accent)
            if (a.suspended) Tag("已挂起")
            if (!a.installed) Tag("已卸载")
            if (auto) Tag("自动")
        }
    }
}


@Composable
private fun PackageAccessSheet(app: TweakApp, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fields = remember {
        linkedMapOf("run_background" to "后台运行", "clipboard_read" to "读取剪贴板",
            "location_background" to "后台定位", "notifications" to "应用通知",
            "activity_recognition" to "活动识别", "body_sensors" to "身体传感器")
    }
    var error by remember { mutableStateOf("") }
    var action by remember { mutableStateOf<Map.Entry<String, String>?>(null) }
    var exempt by remember { mutableStateOf(false) }
    LaunchedEffect(app.pkg) {
        exempt = context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(app.pkg)
    }
    HSheet(close, title = app.label) {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            ListRow("豁免电池优化", trailing = { HSwitch(exempt, { value ->
                scope.launch {
                    val result = PackageAccess.doze(context, app.pkg, value)
                    if (result.ok) exempt = value
                    error = if (result.ok) "" else result.output
                }
            }) })
            fields.entries.forEach { row -> ListRow(row.value, onClick = { action = row }, showChevron = true) }
            if (error.isNotBlank()) Text(error, Modifier.padding(16.dp), color = HoshinoTheme.colors.danger)
        }
    }
    action?.let { row ->
        var status by remember(row) { mutableStateOf("") }
        var changing by remember(row) { mutableStateOf(false) }
        fun update(mode: String?) {
            if (changing) return
            changing = true
            scope.launch {
                try {
                    val result = PackageAccess.appOp(context, app.pkg, row.key, mode)
                    status = if (!result.ok) result.output else when (result.output) {
                        "allow" -> "已允许"
                        "ignore", "deny" -> "已限制"
                        "foreground" -> "仅前台"
                        else -> "系统默认"
                    }
                } finally { changing = false }
            }
        }
        LaunchedEffect(row) { update(null) }
        HDialog(row.value, onDismiss = { action = null }, confirmText = "关闭", onConfirm = { action = null }) {
            Text(status, color = HoshinoTheme.colors.text2)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                HButton("允许", { update("allow") }, compact = true, enabled = !changing)
                HButton("仅前台", { update("foreground") }, compact = true, enabled = !changing)
                HButton("限制", { update("ignore") }, compact = true, enabled = !changing)
                HButton("默认", { update("default") }, compact = true, enabled = !changing)
            }
        }
    }
}

@Composable
private fun SystemTweaks(ready: Boolean, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun run(label: String, cmd: String) = scope.launch { val r = TweaksRunner.run(context, cmd); onMessage(if (r.ok) "$label：已生效" else "$label：失败 ${r.output.take(80)}") }
    val rom = remember { RomFamily.current() }
    val romVersion by androidx.compose.runtime.produceState<String?>(null, rom, ready) {
        value = if (ready && rom.versionProperties.isNotEmpty()) rom.version(context) else null
    }
    val rates = remember {
        context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?.supportedModes?.map { it.refreshRate.roundToInt() }?.filter { it in 30..240 }?.distinct()?.sorted().orEmpty()
    }
    var dpi by remember { mutableStateOf("") }
    var resolution by remember { mutableStateOf("") }
    val pending by app.hoshino.harness.phone.DisplayTrial.pending.collectAsState()
    var seconds by remember { mutableStateOf(0) }
    LaunchedEffect(pending) {
        while (true) {
            val deadline = pending?.expires ?: 0L
            val remaining = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
            seconds = ((remaining + 999) / 1000).toInt()
            if (seconds == 0) break
            kotlinx.coroutines.delay(250)
        }
    }
    fun tryDisplay(setting: app.hoshino.harness.phone.DisplaySetting, value: String) {
        scope.launch {
            val result = app.hoshino.harness.phone.DisplayTrial.start(context, setting, value)
            onMessage(result.output)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        SectionLabel("场景调优")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            var applying by remember { mutableStateOf(false) }
            fun tune(action: String, name: String = "") {
                if (applying) return
                applying = true
                scope.launch {
                    try {
                        val choice = org.json.JSONObject().put("action", action).put("profile", name)
                        val result = app.hoshino.harness.phone.SceneTuning.call(context, choice)
                        onMessage(result.optString(if (result.optBoolean("ok")) "state" else "error"))
                    } finally { applying = false }
                }
            }
            app.hoshino.harness.phone.SceneTuning.Profile.entries.forEach { profile ->
                ListRow(profile.label, showChevron = !applying, onClick = if (applying) null else ({ tune("apply", profile.name) }))
            }
            ListRow("恢复调优前的设置", showChevron = !applying, onClick = if (applying) null else ({ tune("restore") }))
        }
        SectionLabel("系统与通道")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            ListRow(listOfNotNull(rom.label, romVersion).joinToString(" "),
                subtitle = "Android ${android.os.Build.VERSION.RELEASE} · ${rom.batterySettings}")
            ListRow("打开系统电池设置", showChevron = true, onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    .onFailure { onMessage("设备未提供此设置入口") }
            })
        }
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            val rootAvailable = remember { app.hoshino.harness.phone.RootShell.available() }
            var useRoot by remember { mutableStateOf(app.hoshino.harness.phone.RootShell.enabled(context)) }
            ListRow("已 root 时用 root 执行", subtitle = if (rootAvailable) "检测到 su：打开后玩机命令（含 AI 调用）以 root 运行，失败自动退回 shell 权限" else "没检测到 su，当前用 Shizuku / 内置无线调试助手的 shell 权限（免 root 已覆盖绝大多数玩法）",
                trailing = { HSwitch(useRoot, { useRoot = it; app.hoshino.harness.phone.RootShell.setEnabled(context, it) }, enabled = rootAvailable) })
            Hairline()
            ListRow("让 AI 直接玩机", subtitle = "在对话里说「把抖音冻了」「关掉蓝牙打开勿扰」「哪些应用在后台偷跑」，AI 会调用同一套工具执行；清数据、卸载每次都会先问你。")
        }
        SectionLabel("冻结方式")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            var mode by remember { mutableStateOf(TweaksRunner.freezeMode(context)) }
            Column(Modifier.padding(12.dp)) {
                Segmented(AppTweaks.FreezeMode.entries, mode, { it.label.substringBefore("（") }, { mode = it; TweaksRunner.setFreezeMode(context, it) }, Modifier.fillMaxWidth())
                Text(mode.hint + "。每次冻结后都会回读应用状态，没生效会如实告诉你。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2, modifier = Modifier.padding(top = 6.dp))
                Text("小米 / 澎湃 OS：如果「禁用」总被拦，在 开发者选项 里打开「USB 调试（安全设置）」即可放开；不想开就用「挂起」。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3, modifier = Modifier.padding(top = 4.dp))
            }
        }
        SectionLabel("动画速度")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("关闭" to 0f, "0.5×" to 0.5f, "默认" to 1f, "1.5×" to 1.5f).forEach { (l, s) -> HButton(l, { run("动画 $l", AppTweaks.animationScale(s)) }, compact = true, enabled = ready) }
            }
        }
        if (rates.isNotEmpty()) {
            SectionLabel("刷新率")
            GroupCard(Modifier.padding(horizontal = 16.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("自动" to "reset") + rates.map { "$it Hz" to it.toString() }).forEach { (label, value) ->
                        val plan = app.hoshino.harness.phone.SystemTweaks.plan("refresh_rate", value)
                        if (plan is app.hoshino.harness.phone.SystemTweaks.Plan.Shell) HButton(label, {
                            scope.launch {
                                val result = app.hoshino.harness.phone.AgentTweaks.handle(context,
                                    org.json.JSONObject().put("op", "setting").put("setting", "refresh_rate").put("value", value))
                                onMessage(if (result.optBoolean("ok")) "刷新率设置已回读"
                                    else result.optString("error", "设备未采用该刷新率设置"))
                            }
                        }, compact = true, enabled = ready)
                    }
                }
            }
        }
        SectionLabel("屏幕设置试用")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("更改后有 15 秒确认。看不清或离开页面时，设备会恢复原值。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2)
                pending?.takeIf { seconds > 0 }?.let { trial ->
                    HButton("保留${trial.setting.label} · ${seconds} 秒", {
                        scope.launch {
                            onMessage(if (app.hoshino.harness.phone.DisplayTrial.confirm(context, trial.id)) "已保留" else "确认超时或失败，设备将恢复原值")
                        }
                    }, style = BtnStyle.Primary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HTextField(dpi, { dpi = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = "屏幕密度", placeholder = "400")
                    val setting = app.hoshino.harness.phone.DisplaySetting.Density
                    HButton("试用", { tryDisplay(setting, dpi) }, compact = true, enabled = ready && seconds == 0 && setting.accepts(dpi))
                    HButton("恢复默认", { tryDisplay(setting, "reset") }, compact = true, enabled = ready && seconds == 0)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HTextField(resolution, { resolution = it.filter { ch -> ch.isDigit() || ch == 'x' }.take(9) }, Modifier.weight(1f), label = "分辨率", placeholder = "1080x2400")
                    val setting = app.hoshino.harness.phone.DisplaySetting.Size
                    HButton("试用", { tryDisplay(setting, resolution) }, compact = true, enabled = ready && seconds == 0 && setting.accepts(resolution))
                    HButton("恢复默认", { tryDisplay(setting, "reset") }, compact = true, enabled = ready && seconds == 0)
                }
            }
        }
        SectionLabel("开发与显示")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            ListRow("显示触摸点", onClick = null, trailing = {
                Row { HButton("开", { run("显示触摸点", AppTweaks.showTouches(true)) }, compact = true, enabled = ready); HButton("关", { run("显示触摸点", AppTweaks.showTouches(false)) }, style = BtnStyle.Ghost, compact = true, enabled = ready) }
            })
            Hairline()
            ListRow("充电时保持亮屏", onClick = null, trailing = {
                Row { HButton("开", { run("充电亮屏", AppTweaks.stayAwakeCharging(true)) }, compact = true, enabled = ready); HButton("关", { run("充电亮屏", AppTweaks.stayAwakeCharging(false)) }, style = BtnStyle.Ghost, compact = true, enabled = ready) }
            })
        }
        Text("所有改动都记在本机审计日志里；需要恢复时点对应的「默认 / 关 / 恢复」。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3, modifier = Modifier.padding(16.dp))
    }
}

private fun loadApps(ctx: android.content.Context): List<TweakApp> {
    val pm = ctx.packageManager
    @Suppress("DEPRECATION")
    val list = runCatching { pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrDefault(emptyList())
    return list.map { ai ->
        val installed = ai.flags and ApplicationInfo.FLAG_INSTALLED != 0
        TweakApp(
            pkg = ai.packageName,
            label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
            system = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            frozen = !ai.enabled,
            suspended = ai.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
            installed = installed,
        )
    }.sortedWith(compareBy({ !it.frozen }, { it.label.lowercase() }))
}

private val iconCache = android.util.LruCache<String, ImageBitmap>(256)

private fun loadIcon(ctx: android.content.Context, pkg: String): ImageBitmap? {
    iconCache.get(pkg)?.let { return it }
    val px = (36 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(24)
    @Suppress("DEPRECATION")
    val bmp = runCatching { ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES).loadIcon(ctx.packageManager).toBitmap(px, px).asImageBitmap() }.getOrNull()
    if (bmp != null) iconCache.put(pkg, bmp)
    return bmp
}
