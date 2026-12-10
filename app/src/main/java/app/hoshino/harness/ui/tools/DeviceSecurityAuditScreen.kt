package app.hoshino.harness.ui.tools

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hoshino.harness.phone.DevicePermissionStatus
import app.hoshino.harness.phone.DevicePermissionStatus.Item
import app.hoshino.harness.phone.DevicePermissionStatus.Profile
import app.hoshino.harness.phone.DeviceSecurityAudit
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun DeviceSecurityAuditScreen(initialPackage: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val readPreview: (String, Profile) -> DevicePermissionStatus.Preview = remember(ctx) {
        { pkg, profile -> DevicePermissionStatus.read(ctx, pkg, profile) }
    }
    val open: (String, Item?) -> Boolean = remember(ctx) {
        { pkg, item -> DevicePermissionStatus.openSettings(ctx, pkg, item) }
    }
    AuditContent(initialPackage, onBack, readPreview, open)
}

@Composable
internal fun AuditContent(
    initialPackage: String,
    onBack: () -> Unit,
    readPreview: (String, Profile) -> DevicePermissionStatus.Preview,
    openSettings: (String, Item?) -> Boolean,
) {
    val c = HoshinoTheme.colors
    var draft by rememberSaveable(initialPackage) { mutableStateOf(initialPackage) }
    var target by rememberSaveable(initialPackage) { mutableStateOf(initialPackage) }
    var profile by rememberSaveable { mutableStateOf(Profile.MT) }
    var revision by remember { mutableIntStateOf(0) }
    var tip by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val patch = remember(revision) { DeviceSecurityAudit.readPatch() }
    var preview by remember(target, profile, revision) { mutableStateOf<DevicePermissionStatus.Preview?>(null) }
    var allowed by remember(target, profile, revision) { mutableStateOf(DevicePermissionStatus.selection.matches(target, profile)) }
    LaunchedEffect(target, profile, revision, readPreview) {
        if (DevicePermissionStatus.validPackage(target)) preview = withContext(Dispatchers.IO) { readPreview(target, profile) }
    }
    LaunchedEffect(target, profile, allowed, revision) {
        while (allowed) {
            delay(1_000)
            allowed = DevicePermissionStatus.selection.matches(target, profile)
        }
    }
    fun open(item: Item?) {
        tip = if (openSettings(target, item)) "回到本页会重新读取；打开设置不等于已允许。"
        else "此系统未提供可打开的可信设置页。请从系统设置 → 应用查找该应用。"
    }
    PageScaffold("本机体检", onBack, subtitle = "只读检查 · 不需要调试通道") {
        SectionLabel("系统补丁")
        GroupCard {
            ListRow("系统报告的补丁日期", subtitle = "${patch.reported ?: "不可读取"}  ·  Android SDK ${patch.sdk}", icon = HIcons.Shield)
            Hairline()
            ListRow("离线参考：2026-12-05", subtitle = when (patch.referenceStatus) {
                "stale" -> "内置参考已过期。只能与这期公告比较，不能判断是否已是最新。"
                "clock_before_reference" -> "设备日期早于内置公告发布日期，不能比较。"
                else -> "Android 安全公告 · 发布于 2026-12-07；不会联网扫描。"
            })
        }
        Text(patch.description, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = HoshinoTheme.type.caption, color = c.text2)
        SectionLabel("单个应用")
        Column(Modifier.padding(horizontal = 16.dp)) {
            HTextField(draft, { draft = it.take(255); tip = "" }, Modifier.fillMaxWidth().testTag("audit-target"), placeholder = "输入完整应用包名")
            HButton("读取该应用", {
                val pkg = draft.trim()
                if (DevicePermissionStatus.validPackage(pkg)) {
                    if (pkg != target) DevicePermissionStatus.selection.clear()
                    target = pkg
                    revision++
                    tip = ""
                } else tip = "请输入完整包名，例如 com.example.app。"
            }, compact = true)
        }
        Segmented(Profile.entries, profile, { it.label }, {
            if (profile != it) {
                DevicePermissionStatus.selection.clear()
                profile = it
                tip = ""
            }
        }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        val snap = preview
        if (snap == null) {
            Text("正在读取所选应用…", Modifier.padding(16.dp), color = c.text2)
        } else if (!snap.available) {
            Text("当前用户下不可见、未安装或系统拒绝读取；不能据此断言该应用不存在。", Modifier.padding(16.dp), color = c.text2)
        } else {
            Text("正在查看：${snap.pkg}", Modifier.padding(horizontal = 16.dp), style = HoshinoTheme.type.caption, color = c.text2)
            GroupCard {
                snap.rows.forEachIndexed { i, row ->
                    if (i > 0) Hairline()
                    val declaration = when (row.declared) { true -> "清单已声明"; false -> "清单未声明"; null -> "非普通清单权限" }
                    ListRow(row.item.label, subtitle = "${row.status.label} · $declaration", showChevron = row.status != DevicePermissionStatus.Status.UNSUPPORTED,
                        onClick = if (row.status == DevicePermissionStatus.Status.UNSUPPORTED) null else ({ open(row.item) }))
                }
            }
            Text("声明不等于已授权。安卓不向本应用开放的第三方状态会显示「不可读取」。点一项可自行到系统设置查看。", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = HoshinoTheme.type.caption, color = c.text2)
            snap.metadata?.let { meta ->
                SectionLabel("该应用的配置标记")
                GroupCard {
                    ListRow("导出且清单启用的组件：${meta.exported}", subtitle = "其中 ${meta.withoutDeclaredGuard} 项未见声明级权限保护。桌面入口通常需要导出；此计数不是漏洞数。")
                    Hairline()
                    val flags = buildList {
                        if (meta.debuggable) add("允许调试")
                        if (meta.backupFlag) add("允许备份")
                        if (meta.cleartextFlag) add("明文流量标记")
                    }
                    ListRow(if (flags.isEmpty()) "未观察到这三种标记" else flags.joinToString(" · "), subtitle = "只看清单标记，不代表实际流量、备份状态或全部行为。")
                }
            }
            HButton(if (allowed) "撤销 Agent 只读预览" else "允许 Agent 查看本项 10 分钟", {
                if (allowed) DevicePermissionStatus.selection.clear() else DevicePermissionStatus.selection.allow(target, profile)
                allowed = DevicePermissionStatus.selection.matches(target, profile)
                tip = if (allowed) "Agent 仅可读取这个应用和预设的摘要，不能改权限。进程重启后失效。" else "已撤销只读预览。"
            }, Modifier.padding(horizontal = 16.dp), style = BtnStyle.Ghost)
        }
        if (tip.isNotEmpty()) Text(tip, Modifier.padding(16.dp), style = HoshinoTheme.type.caption, color = c.accent)
    }
}
