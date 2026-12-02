package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.components.shareText
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import app.hoshino.harness.core.CrashRecorder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * m2.27「关于 › 崩溃记录」：本机 filesDir/crash 里最近的崩溃（版本、设备、栈、最近悬浮层事件）。
 * 可查看全文、复制、分享（交给用户自己选发给谁，Hoshino 不上传）、清空。AI 经 self_inspect 的 recentCrashes 也能读到。
 */
@Composable
fun CrashLogEntry() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val count = remember(open) { CrashRecorder.list(context).size }
    Spacer(Modifier.height(12.dp))
    GroupCard { ListRow("崩溃记录", subtitle = if (count == 0) "没有记录" else "最近 $count 次", icon = HIcons.Warning, showChevron = true, onClick = { open = true }) }
    if (open) HSheet(onDismiss = { open = false }, title = "崩溃记录") { CrashLogBody() }
}

@Composable
private fun CrashLogBody() {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val context = LocalContext.current
    var revision by remember { mutableStateOf(0) }
    val entries = remember(revision) { CrashRecorder.list(context) }
    var shown by remember { mutableStateOf<CrashRecorder.Entry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("M月d日 HH:mm:ss", Locale.CHINA) }
    Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val open = shown
        if (open == null) {
            if (entries.isEmpty()) Text("没有崩溃记录。", style = t.body, color = c.text2, modifier = Modifier.padding(horizontal = 20.dp))
            else GroupCard {
                entries.forEachIndexed { i, e ->
                    if (i > 0) Hairline()
                    ListRow(fmt.format(Date(e.at)), subtitle = e.headline, showChevron = true, onClick = { shown = e })
                }
            }
            Text("只存在本机，不上传。需要反馈时用「分享」自己选择发给谁。", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
            HButton("清空崩溃记录", { confirmClear = true }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = BtnStyle.Danger, enabled = entries.isNotEmpty())
        } else {
            val text = remember(open) { runCatching { open.file.readText() }.getOrDefault("（读取失败）") }
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("返回", { shown = null }, Modifier.weight(1f), style = BtnStyle.Secondary)
                HButton("复制", { copyToClipboard(context, text) }, Modifier.weight(1f), icon = HIcons.Copy)
                HButton("分享", { shareText(context, text) }, Modifier.weight(1f), style = BtnStyle.Secondary)
            }
            GroupCard {
                SelectionContainer {
                    Text(text, style = t.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp), color = c.text, modifier = Modifier.horizontalScroll(rememberScrollState()).padding(16.dp))
                }
            }
        }
    }
    if (confirmClear) HDialog("清空崩溃记录？", { confirmClear = false }, confirmText = "清空", onConfirm = { CrashRecorder.clear(context); confirmClear = false; revision++ }, danger = true) {
        Text("会删除这台设备上保存的全部崩溃记录。", style = t.body, color = c.text2)
    }
}
