package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.LocalWorkbench
import app.hoshino.harness.workbench.PreferenceNote
import app.hoshino.harness.workbench.Tracker
import app.hoshino.harness.workbench.TrackerEntry
import app.hoshino.harness.workbench.trackerDays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId

private fun number(value: Double): String = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }.format(value)

@Composable
internal fun TrackersScreen(onBack: () -> Unit, onMicroTools:(()->Unit)?=null) {
    val context = LocalContext.current
    val store = remember(context) { LocalWorkbench.of(context) }
    val revision by store.revision.collectAsState()
    val trackers = remember(revision) { store.trackers() }
    var opened by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    val tracker = trackers.firstOrNull { it.id == opened }
    if (tracker != null) {
        TrackerScreen(tracker, store) { opened = null }
        return
    }
    PageScaffold("工作台", onBack, actions = { IconBtn(HIcons.Plus, "新建记录器", { adding = true }) }) {
        if(onMicroTools!=null) HButton("我的微工具",onMicroTools,Modifier.fillMaxWidth().padding(horizontal=20.dp),style=BtnStyle.Secondary,icon=HIcons.Layers)
        if (trackers.isEmpty()) {
            EmptyState("还没有记录器", subtitle = "记录饮水、开支或习惯。也可以请 AI 帮你创建。", icon = HIcons.Chart)
            HButton("新建记录器", { adding = true }, Modifier.padding(horizontal = 20.dp).fillMaxWidth(), style = BtnStyle.Primary)
        } else GroupCard {
            trackers.forEachIndexed { index, item ->
                if (index > 0) Hairline()
                ListRow(item.title, subtitle = item.target?.let { "每日目标 ${number(it)} ${item.unit}" } ?: item.unit, icon = HIcons.Chart, showChevron = true, onClick = { opened = item.id })
            }
        }
    }
    if (adding) TrackerEditor(store) { saved ->
        adding = false
        if (saved != null) opened = saved
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackerEditor(store: LocalWorkbench, close: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var title by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    HSheet({ close(null) }, title = "新建记录器") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("饮水", { title = "饮水"; unit = "毫升"; target = "2000" }, compact = true)
                HButton("开支", { title = "开支"; unit = "元"; target = "" }, compact = true)
                HButton("习惯", { title = "习惯"; unit = "次"; target = "1" }, compact = true)
            }
            HTextField(title, { title = it }, label = "名称")
            HTextField(unit, { unit = it }, label = "单位")
            HTextField(target, { target = it }, label = "每日目标（可选）", keyboardType = KeyboardType.Decimal)
            error?.let { Text(it, color = c.danger, style = t.caption) }
            HButton("固定到工作台", {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val goal = target.takeIf(String::isNotBlank)?.let { it.toDoubleOrNull() ?: error("请输入有效目标") }
                            store.createTracker(title, unit, goal).id
                        }
                    }
                    busy = false
                    result.onSuccess(close).onFailure { error = it.message }
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !busy && title.isNotBlank() && unit.isNotBlank())
        }
    }
}

@Composable
private fun TrackerScreen(tracker: Tracker, store: LocalWorkbench, onBack: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by store.revision.collectAsState()
    val entries = remember(revision, tracker.id) { store.entries(tracker.id).asReversed() }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val week = remember(entries, today, zone) { trackerDays(entries, today, zone) }
    var logging by remember { mutableStateOf(false) }
    var removeTracker by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<TrackerEntry?>(null) }
    PageScaffold(tracker.title, onBack, actions = { IconBtn(HIcons.Trash, "移除记录器", { removeTracker = true }) }) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("今天 ${number(week.getValue(today))} ${tracker.unit}", style = t.headline, color = c.text)
            tracker.target?.let { Text("每日目标 ${number(it)} ${tracker.unit}", style = t.caption, color = c.text2) }
            val max = maxOf(1.0, week.values.maxOrNull() ?: 0.0, tracker.target ?: 0.0)
            Text("最近 7 天", style = t.bodyMedium, color = c.text)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                for ((day, total) in week) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(number(total), style = t.footnote, color = c.text2, maxLines = 1)
                        Box(Modifier.height(60.dp), contentAlignment = Alignment.BottomCenter) {
                            val height = if (total == 0.0) 2.dp else (60 * (total / max).coerceIn(0.07, 1.0)).toFloat().dp
                            Box(Modifier.width(14.dp).height(height).clip(HoshinoShapes.pill).background(if (day == today) c.accent else c.edge))
                        }
                        Text("${day.monthValue}/${day.dayOfMonth}", style = t.footnote, color = c.text3)
                    }
                }
            }
            HButton("记一笔", { logging = true }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, icon = HIcons.Plus)
        }
        if (entries.isNotEmpty()) {
            SectionLabel("最近记录")
            GroupCard {
                entries.take(30).forEachIndexed { index, entry ->
                    if (index > 0) Hairline()
                    val label = relativeTime(entry.at)
                    ListRow("${number(entry.value)} ${tracker.unit}", subtitle = listOf(label, entry.note).filter(String::isNotBlank).joinToString(" · "), onClick = { removing = entry })
                }
            }
        }
    }
    if (logging) EntryEditor(tracker, store) { logging = false }
    if (removeTracker) HDialog("移除记录器？", { removeTracker = false }, confirmText = "移除", danger = true, onConfirm = {
        removeTracker = false
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { store.removeTracker(tracker.id) } }
            result.onSuccess { onBack() }.onFailure { toast(context, it.message ?: "无法移除记录器") }
        }
    }) { Text("这个记录器和其中的记录将一起移除。") }
    removing?.let { entry ->
        HDialog("删除这条记录？", { removing = null }, confirmText = "删除", danger = true, onConfirm = {
            removing = null
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { store.removeEntry(tracker.id, entry.id) } }
                    .onFailure { toast(context, it.message ?: "无法删除记录") }
            }
        }) { Text("${number(entry.value)} ${tracker.unit}") }
    }
}

@Composable
private fun EntryEditor(tracker: Tracker, store: LocalWorkbench, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var value by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    HSheet(onClose, title = "记一笔") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HTextField(value, { value = it }, label = "数量（${tracker.unit}）", keyboardType = KeyboardType.Decimal)
            HTextField(note, { note = it }, label = "备注（可选）")
            problem?.let { Text(it, color = HoshinoTheme.colors.danger, style = HoshinoTheme.type.caption) }
            HButton("保存", {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { store.log(tracker.id, value.toDoubleOrNull() ?: error("请输入有效数量"), note) } }
                    busy = false
                    result.onSuccess { onClose() }.onFailure { problem = it.message }
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !busy && value.isNotBlank())
        }
    }
}

@Composable
internal fun PreferencesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { LocalWorkbench.of(context) }
    val scope = rememberCoroutineScope()
    val revision by store.revision.collectAsState()
    val enabled = remember(revision) { store.preferencesEnabled() }
    val notes = remember(revision) { store.preferences() }
    var edit by remember { mutableStateOf<PreferenceNote?>(null) }
    var clear by remember { mutableStateOf(false) }
    fun mutate(action: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(action) }.onFailure { toast(context, it.message ?: "无法更新偏好") }
        }
    }
    PageScaffold("偏好记忆", onBack, actions = { IconBtn(HIcons.Plus, "添加偏好", { edit = PreferenceNote("", "") }) }) {
        GroupCard {
            ListRow("对话可使用已保存的偏好", subtitle = "开启后，条目会随对话发给当前模型。请避免写入密码或个人证件信息。", trailing = {
                HSwitch(enabled, { active -> mutate { store.enablePreferences(active) } })
            })
        }
        if (notes.isEmpty()) EmptyState("还没有偏好", subtitle = "可以先添加你喜欢的回答语言或格式。", icon = HIcons.Edit)
        else {
            GroupCard {
                notes.forEachIndexed { index, note ->
                    if (index > 0) Hairline()
                    ListRow(note.key, subtitle = note.description, icon = HIcons.Edit, showChevron = true, onClick = { edit = note })
                }
            }
            HButton("忘记全部偏好", { clear = true }, Modifier.padding(horizontal = 20.dp), style = BtnStyle.DangerSoft)
        }
    }
    edit?.let { original ->
        PreferenceEditor(original, store, onDelete = { mutate { store.forget(original.key) }; edit = null }, onDismiss = { edit = null })
    }
    if (clear) HDialog("忘记所有偏好？", { clear = false }, confirmText = "忘记", danger = true, onConfirm = {
        mutate(store::forgetAll)
        clear = false
    }) { Text("已保存的偏好将从此设备移除。已有对话不会随之清除。") }
}

@Composable
private fun PreferenceEditor(original: PreferenceNote, store: LocalWorkbench, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(original.key) }
    var note by remember { mutableStateOf(original.description) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val existing = original.key.isNotEmpty()
    HSheet(onDismiss, title = if (existing) "编辑偏好" else "添加偏好") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (existing) Text(original.key, style = HoshinoTheme.type.bodyMedium, color = HoshinoTheme.colors.text)
            else HTextField(key, { key = it }, label = "名称", placeholder = "回答语言")
            HTextField(note, { note = it }, label = "偏好", placeholder = "默认用简体中文", singleLine = false, minLines = 2)
            problem?.let { Text(it, color = HoshinoTheme.colors.danger, style = HoshinoTheme.type.caption) }
            HButton("保存", {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { store.remember(key, note) } }
                    busy = false
                    result.onSuccess { onDismiss() }.onFailure { problem = it.message }
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = !busy && key.isNotBlank() && note.isNotBlank())
            if (existing) HButton("忘记这条偏好", onDelete, style = BtnStyle.DangerSoft)
        }
    }
}
