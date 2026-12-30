package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private val choices = linkedMapOf("auto" to "双核自动", "codex" to "Codex", "dsh" to "DSH")

@Composable
internal fun DualCoreBadge(id: String?, title: String, connected: Boolean, running: Boolean,
    onOpen: (String) -> Unit, notice: (String) -> Unit) {
    var mode by remember(id) { mutableStateOf("auto") }
    var available by remember(id) { mutableStateOf(false) }
    var runtime by remember(id, connected) { mutableStateOf<CurrentRuntime?>(null) }
    var details by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var editing by remember(id) { mutableStateOf(false) }
    var panel by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    val desk=LocalDesk.current
    LaunchedEffect(id, connected, running, editing, details, refresh,desk?.rev) {
        if (connected) {
            try {
                val s = controlM4(id.orEmpty(), "status")
                runtime = CurrentRuntime.read(s)
                mode = s.optString("choice", "auto")
                available = s.optBoolean("embedded")
            } catch (e: CancellationException) { throw e } catch (_: Exception) { available = false; runtime = null }
        }
    }
    Box {
        CorePill(mode, connected && available) { editing = true }
        DropdownMenu(expanded = editing, onDismissRequest = { editing = false }) {
            choices.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) },
                    leadingIcon = { if (value == mode) Icon(HIcons.Check, null, tint = M4Mint) },
                    enabled = connected && !running && !id.isNullOrBlank() && (value != "codex" || available),
                    onClick = {
                        editing = false
                        scope.launch {
                            try {
                                val state = controlM4(id.orEmpty(), "select", JSONObject().put("core", value))
                                mode = state.optString("choice", mode)
                                desk?.run?.invoke(DeskCommand.Refresh)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { notice("切换未成功，请在本轮结束后重试") }
                        }
                    })
            }
            HorizontalDivider(color = c.line)
            if(desk!=null) DropdownMenuItem(text={ Text("多窗工作台") },leadingIcon={ Icon(HIcons.Layers,null) },
                enabled=desk.enabled,onClick={ editing=false; desk.run(DeskCommand.Canvas) })
            DropdownMenuItem(text = { Text("交付控制台") }, leadingIcon = { Icon(HIcons.Gauge, null) },
                onClick = { editing = false; panel = true })
            DropdownMenuItem(text = {
                Text(runtime?.let { "运行环境 · ${it.name}" } ?: "运行环境")
            }, leadingIcon = { Icon(HIcons.Cpu, null) }, onClick = { editing = false; details = true })
            if (running || id.isNullOrBlank())
                M4Note(if (running) "本轮结束后可切换" else "先打开或新建会话", Modifier.padding(12.dp))
        }
    }
    if (details) CurrentRuntimeDialog(runtime, connected, { refresh++ }, { details = false })
    if (panel) Dialog(onDismissRequest = { panel = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DeliveryHudScreen(id.orEmpty(), title, connected, { panel = false }) { next ->
            panel = false
            onOpen(next)
        }
    }
}

@Composable
internal fun CorePill(mode: String, ready: Boolean, open: () -> Unit) {
    val c = HoshinoTheme.colors
    val ink = if (ready) M4Mint else c.text2
    Box(Modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = open)
        .semantics { contentDescription = "选择内核或打开交付控制台" }, contentAlignment = Alignment.Center) {
        Row(Modifier.background(ink.copy(.11f), RoundedCornerShape(30.dp))
            .padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            M4Dot(ink)
            Spacer(Modifier.width(5.dp))
            Text(choices[mode] ?: "自动", color = ink, style = HoshinoTheme.type.footnote,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(HIcons.ChevronDown, null, Modifier.size(13.dp), tint = ink)
        }
    }
}
