package app.hoshino.harness.ui.tools

import app.hoshino.harness.ui.appGlassOnly
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import app.hoshino.harness.phone.PackageAccess
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCheckbox
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun matches(a: TweakApp, f: AppFilter, auto: List<String>) = when (f) {
    AppFilter.User -> a.installed && !a.system
    AppFilter.System -> a.installed && a.system
    AppFilter.Frozen -> a.installed && (a.frozen || a.suspended)
    AppFilter.Removed -> !a.installed
    AppFilter.Auto -> a.pkg in auto
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun AppRow(a: TweakApp, checked: Boolean, auto: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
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
internal fun PackageAccessSheet(app: TweakApp, close: () -> Unit) {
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

internal fun loadApps(ctx: android.content.Context): List<TweakApp> {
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
