package app.hoshino.harness.ui.workbench

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.DailyQuietHours
import app.hoshino.harness.workbench.DeviceUsage
import app.hoshino.harness.workbench.ForegroundUsage
import app.hoshino.harness.workbench.QuietHours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime

@Composable
internal fun DeviceUsageScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var revision by remember { mutableStateOf(0) }
    var usageAllowed by remember { mutableStateOf(DeviceUsage.granted(context)) }
    var quietAllowed by remember { mutableStateOf(QuietHours.granted(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        usageAllowed = DeviceUsage.granted(context)
        quietAllowed = QuietHours.granted(context)
        revision++
    }
    var quiet by remember { mutableStateOf(QuietHours.read(context)) }
    var editing by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf(1) }
    var rows by remember { mutableStateOf<List<ForegroundUsage>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(days, usageAllowed, revision) {
        rows = null
        failure = null
        if (usageAllowed) {
            withContext(Dispatchers.IO) { runCatching { DeviceUsage.read(context, days, 50) } }
                .onSuccess { rows = it }.onFailure { failure = "暂时无法读取设备用量" }
        }
    }
    PageScaffold("设备用量", onBack) {
        SectionLabel("定时勿扰")
        GroupCard {
            ListRow(
                "每天进入优先勿扰",
                subtitle = quiet?.let { "${it.start} – ${it.end}" } ?: "未设置",
                icon = HIcons.Clock,
                showChevron = true,
                onClick = {
                    quietAllowed = QuietHours.granted(context)
                    if (quietAllowed) editing = true else runCatching {
                        permission.launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    }.onFailure { toast(context, "请从系统设置授予勿扰模式使用权") }
                },
            )
        }
        SectionLabel("应用前台停留")
        if (!usageAllowed) {
            EmptyState("需要使用情况访问权", subtitle = "授权后，Hoshino 在本机统计应用的前台停留时间。", icon = HIcons.Chart)
            HButton("打开系统设置", {
                runCatching { permission.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                    .onFailure { toast(context, "请从系统设置打开使用情况访问权") }
            }, Modifier.padding(horizontal = 20.dp), style = BtnStyle.Primary)
        } else {
            Segmented(listOf(1, 7), days, { if (it == 1) "今天" else "最近 7 天" }, { days = it },
                Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            failure?.let { Text(it, style = t.caption, color = c.danger, modifier = Modifier.padding(20.dp)) }
            val entries = rows
            if (entries?.isEmpty() == true) EmptyState("没有前台使用记录", icon = HIcons.Chart)
            else if (entries != null) GroupCard {
                entries.forEachIndexed { index, item ->
                    if (index > 0) Hairline()
                    val minutes = item.millis / 60_000L
                    val duration = if (minutes >= 60) "${minutes / 60} 小时 ${minutes % 60} 分" else if (minutes >= 1) "$minutes 分" else "${item.millis / 1000} 秒"
                    ListRow(item.label, subtitle = item.packageId, value = duration)
                }
            }
        }
    }
    if (editing) QuietHoursSheet(quiet) {
        quiet = QuietHours.read(context)
        editing = false
    }
}

@Composable
private fun QuietHoursSheet(existing: DailyQuietHours?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf(existing?.start?.toString() ?: "22:30") }
    var end by remember { mutableStateOf(existing?.end?.toString() ?: "07:00") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun submit(enabled: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val hours = if (enabled) {
                        val a = runCatching { LocalTime.parse(start.trim()) }.getOrElse { error("开始时间请按 22:30 这样的格式填写") }
                        val b = runCatching { LocalTime.parse(end.trim()) }.getOrElse { error("结束时间请按 07:00 这样的格式填写") }
                        DailyQuietHours(a, b)
                    } else null
                    QuietHours.save(context, hours)
                }
            }
            busy = false
            result.onSuccess { onClose() }.onFailure { error = it.message }
        }
    }
    HSheet(onClose, title = "定时勿扰") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("按设备的当地时间运行，跨夜也有效。系统休眠时可能延后几分钟。", style = HoshinoTheme.type.caption)
            HTextField(start, { start = it }, label = "开始时间")
            HTextField(end, { end = it }, label = "结束时间")
            error?.let { Text(it, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.danger) }
            HButton("保存并启用", { submit(true) }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !busy)
            if (existing != null) HButton("关闭这条勿扰计划", { submit(false) }, enabled = !busy)
        }
    }
}
