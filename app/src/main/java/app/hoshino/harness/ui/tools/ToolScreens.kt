package app.hoshino.harness.ui.tools

import app.hoshino.harness.ui.appChrome
import app.hoshino.harness.ui.appGlassOnly
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.TerminalStream
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch

// ================================================================ 终端

@Composable
fun TerminalScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val terminals by vm.terminals.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val scope = rememberCoroutineScope()
    var activeId by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var ctrl by remember { mutableStateOf(false) }
    val history = remember { mutableListOf<String>() }
    var historyIndex by remember { mutableStateOf(-1) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        if (vm.terminals.value.isEmpty()) activeId = vm.client.openTerminal()
        else if (activeId == null) activeId = vm.terminals.value.first().id
    }
    val active = terminals.firstOrNull { it.id == activeId } ?: terminals.firstOrNull()
    LaunchedEffect(active?.lines?.size) {
        val n = active?.lines?.size ?: 0
        if (n > 0) listState.scrollToItem(n - 1)
    }

    fun submit() {
        val id = active?.id ?: return
        val cmd = input
        if (cmd.isNotBlank()) history.add(0, cmd)
        historyIndex = -1
        input = ""
        scope.launch { vm.client.terminalInput(id, cmd) }
    }

    PageScaffold("终端", onBack, subtitle = "proot · Alpine", scrollable = false, actions = {
        IconBtn(HIcons.Plus, "新标签", { scope.launch { activeId = vm.client.openTerminal() } })
    }) {
        // 标签
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            terminals.forEach { term ->
                val sel = term.id == active?.id
                Row(
                    Modifier.appChrome(HoshinoShapes.pill, if (sel) c.surface2 else c.bg, emphasized = sel).clickable { activeId = term.id }.padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(term.title, style = t.codeSmall, color = if (sel) c.text else c.text2)
                    Box(Modifier.size(28.dp).clip(CircleShape).appGlassOnly(CircleShape, c.fill).clickable { scope.launch { vm.client.closeTerminal(term.id) } }, contentAlignment = Alignment.Center) {
                        HIcon(HIcons.Close, size = 12.dp, tint = c.text3)
                    }
                }
            }
        }
        Hairline()
        Box(Modifier.fillMaxWidth().weight(1f).background(c.surface2)) {
            if (active == null) {
                EmptyState("没有打开的终端", icon = HIcons.Terminal)
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    items(active.lines) { line ->
                        Text(
                            line.text,
                            style = t.code,
                            color = when (line.stream) {
                                TerminalStream.Input -> c.text
                                TerminalStream.Output -> c.text2
                                TerminalStream.Error -> c.danger
                            },
                        )
                    }
                }
            }
        }
        Hairline()
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().appGlassOnly(HoshinoShapes.pill, c.fill).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$", style = t.code, color = c.accent)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (input.isEmpty()) Text("输入命令", style = t.code, color = c.text3)
                    BasicTextField(
                        value = input,
                        onValueChange = {
                            if (ctrl && it.length == input.length + 1) {
                                val ch = it.last().lowercaseChar()
                                ctrl = false
                                if (ch == 'c') {
                                    active?.let { a -> scope.launch { vm.client.terminalInput(a.id, "^C") } }
                                    input = ""
                                } else if (ch == 'l') {
                                    active?.let { a -> scope.launch { vm.client.terminalInput(a.id, "clear") } }
                                    input = ""
                                } else input = it
                            } else input = it
                        },
                        singleLine = true,
                        textStyle = t.code.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onSend = { submit() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                IconBtn(HIcons.ArrowUp, "执行", { submit() }, tint = c.text)
            }
            // 快捷键条
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyChip("Tab") { input += "\t" }
                KeyChip("Ctrl", active = ctrl) { ctrl = !ctrl }
                KeyChip("Esc") { input = "" }
                KeyChip("↑") {
                    if (history.isNotEmpty()) {
                        historyIndex = (historyIndex + 1).coerceAtMost(history.size - 1)
                        input = history[historyIndex]
                    }
                }
                KeyChip("↓") {
                    if (historyIndex > 0) {
                        historyIndex -= 1; input = history[historyIndex]
                    } else {
                        historyIndex = -1; input = ""
                    }
                }
                KeyChip("/") { input += "/" }
                KeyChip("-") { input += "-" }
                KeyChip("|") { input += "|" }
                KeyChip("~") { input += "~" }
            }
        }
    }
}

@Composable
private fun KeyChip(label: String, active: Boolean = false, onClick: () -> Unit) {
    val c = HoshinoTheme.colors
    Box(
        Modifier.heightIn(min = 36.dp).clip(HoshinoShapes.small)
            .background(if (active) c.accent else c.surface)
            .hairlineCard(if (active) c.accent else c.surface, c.line, HoshinoShapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HoshinoTheme.type.code, color = if (active) c.onAccent else c.text)
    }
}
