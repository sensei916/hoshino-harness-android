package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch

@Composable
internal fun ModelEditSheet(
    model: ModelInfo,
    isNew: Boolean,
    showHostedSearch: Boolean = true,
    onProbe: suspend (String) -> String,
    onSave: (ModelInfo) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var id by remember { mutableStateOf(model.id) }
    var display by remember { mutableStateOf(model.displayName) }
    var ctx by remember { mutableStateOf(model.contextLength.toString()) }
    var maxOut by remember { mutableStateOf(model.maxOutput.takeIf { it > 0 }?.toString().orEmpty()) }
    var visionChoice by remember { mutableStateOf<Boolean?>(if (isNew || model.visionAuto) null else model.vision) }
    val vision = visionChoice ?: app.hoshino.harness.core.inferredModelVision(id.trim())
    var reasoningChoice by remember { mutableStateOf<Boolean?>(if (isNew || model.reasoningAuto) null else model.reasoning) }
    val reasoning = reasoningChoice ?: app.hoshino.harness.core.inferredModelReasoning("", id.trim())
    var effort by remember { mutableStateOf(model.defaultEffort) }
    var searchMode by remember { mutableStateOf(dev.hoshino.bridge.WebSearchMode.of(model.webSearchMode)) }
    var searchMethod by remember { mutableStateOf(model.webSearchMethod) }
    var probing by remember { mutableStateOf(false) }
    var probedId by remember { mutableStateOf(model.id) }
    var probeError by remember { mutableStateOf<String?>(null) }
    val probeScope = rememberCoroutineScope()
    HSheet(onDismiss = onDismiss, title = if (isNew) "添加模型" else "编辑模型") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            HTextField(id, { id = it }, label = "模型 ID", placeholder = "claude-sonnet-4-5", mono = true)
            HTextField(display, { display = it }, label = "显示名", placeholder = "Claude Sonnet 4.5")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HTextField(ctx, { ctx = it.filter(Char::isDigit) }, Modifier.weight(1f), label = "上下文长度", mono = true, keyboardType = KeyboardType.Number)
                HTextField(maxOut, { maxOut = it.filter(Char::isDigit) }, Modifier.weight(1f), label = "最大输出", placeholder = "自动", mono = true, keyboardType = KeyboardType.Number)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("支持图片", style = t.body, color = c.text, modifier = Modifier.weight(1f))
                HSettingsSwitch(vision, { visionChoice = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("支持推理", style = t.body, color = c.text, modifier = Modifier.weight(1f))
                HSettingsSwitch(reasoning, { reasoningChoice = it; if (!it) effort = ReasoningEffort.Off })
            }
            Column {
                Text("默认推理等级", style = t.caption, color = c.text2)
                Spacer(Modifier.height(6.dp))
                Segmented(ReasoningEffort.modelDefaults, effort, { it.label }, { effort = it }, Modifier.fillMaxWidth(), enabled = reasoning)
            }
            if (showHostedSearch) Column {
                // Model-hosted web search: preferred over Hoshino's own search tool, which stays as the fallback.
                Text("模型自带联网搜索", style = t.caption, color = c.text2)
                Spacer(Modifier.height(6.dp))
                Segmented(dev.hoshino.bridge.WebSearchMode.entries, searchMode, { it.label }, { searchMode = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("检测结果：" + dev.hoshino.bridge.WebSearchMethods.label(searchMethod), style = t.caption, color = c.text3, modifier = Modifier.weight(1f))
                    HButton(if (probing) "检测中…" else "检测", {
                        probing = true; probeError = null
                        probeScope.launch {
                            val target = id.trim()
                            runCatching { onProbe(target) }.onSuccess { searchMethod = it; probedId = target }.onFailure { probeError = it.message ?: "检测失败" }
                            probing = false
                        }
                    }, style = BtnStyle.Ghost, compact = true, enabled = !probing && id.isNotBlank())
                }
                probeError?.let { Text(it, style = t.caption, color = c.danger) }
                Text("自动：使用检测到的方式，不可用时用 Hoshino 内置搜索；强制开：总是尝试模型自带搜索；关：只用内置搜索。检测会向该模型发送几次很小的请求。", style = t.caption, color = c.text3)
            } else {
                Text("Gemini 原生协议目前使用 Hoshino 内置搜索。", style = t.caption, color = c.text3)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isNew) HButton("删除", onDelete, Modifier.weight(1f), style = BtnStyle.Secondary)
                HButton(
                    "保存",
                    {
                        onSave(
                            ModelInfo(
                                id.trim(), display.trim().ifBlank { id.trim() },
                                ctx.toIntOrNull() ?: 0, maxOut.toIntOrNull() ?: 0, vision, reasoning, effort,
                                searchMode.key, if (id.trim() == probedId) searchMethod else "",
                                if (id.trim() == model.id) model.reasoningLevels else emptyList(),
                                reasoningAuto = reasoningChoice == null, visionAuto = visionChoice == null,
                            ),
                        )
                    },
                    Modifier.weight(1f),
                    style = BtnStyle.Primary,
                    enabled = id.isNotBlank(),
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
