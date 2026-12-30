package app.hoshino.harness.ui.settings

import app.hoshino.harness.ui.appGlassOnly
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.storedType
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.formatTokens
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch

/** 供应商详情：字段 + 模型列表（拉取 / 手动添加 / 每模型默认推理等级）+ 测试连接 */
@Composable
fun ProviderEditScreen(vm: ConfigViewModel, providerId: String, onBack: () -> Unit) {
    app.hoshino.harness.ui.components.SecureKeyScope()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val scope = rememberCoroutineScope()
    CollectToasts(vm)

    val isNew = providerId.startsWith("new:")
    val initial: Provider = remember(providerId) {
        if (isNew) {
            val cp = vm.client.catalog.firstOrNull { it.id == providerId.removePrefix("new:") } ?: vm.client.catalog.last()
            val id = if (cp.protocol == ProviderProtocol.GeminiNative) dev.hoshino.bridge.GEMINI_ROUTE_ID else "pv${System.currentTimeMillis()}"
            Provider(id, cp.name, cp.id, cp.protocol, cp.baseUrl, "", emptyList(), true, emptyList())
        } else {
            vm.providers.value.firstOrNull { it.id == providerId }
                ?: Provider(providerId, "未知供应商", "custom", ProviderProtocol.OpenAICompatible, "", "", emptyList(), true, emptyList())
        }
    }
    var name by remember { mutableStateOf(initial.name) }
    var protocol by remember { mutableStateOf(initial.protocol) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(if (initial.apiKey == "••••••••") "" else initial.apiKey) }
    var headers by remember { mutableStateOf(initial.headers.joinToString("\n") { "${it.first}: ${it.second}" }) }
    var enabled by remember { mutableStateOf(initial.enabled) }
    var models by remember { mutableStateOf(initial.models) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var editModel by remember { mutableStateOf<ModelInfo?>(null) }
    var editIsNew by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmOldDefaults by remember { mutableStateOf(false) }
    val oldDefaults = models.filter { it.maxOutput == 4096 && it.contextLength == 128000 &&
        !it.vision && !it.reasoning && it.reasoningLevels.isEmpty() && it.defaultEffort == ReasoningEffort.Off }.map { it.id }.toSet()
    if (confirmOldDefaults) HDialog("让旧模型配置自动适配？",
        onDismiss = { confirmOldDefaults = false }, confirmText = "改为自动", onConfirm = {
            models = models.map { row ->
                if (row.id !in oldDefaults) row else row.copy(maxOutput = 0, reasoningAuto = true, visionAuto = true,
                    vision = app.hoshino.harness.core.inferredModelVision(row.id),
                    reasoning = app.hoshino.harness.core.inferredModelReasoning(protocol.storedType(), row.id))
            }
            confirmOldDefaults = false
        }) {
        Text("有 ${oldDefaults.size} 个模型的设置和旧版默认值完全一致。只把这几项的 4096 上限以及默认关闭的推理和读图改为自动；如果 4096 是你刻意设置的，请取消。确认后点保存。", style = t.body, color = c.text)
    }
    var health by remember { mutableStateOf<String?>(null) }
    if (health != null) app.hoshino.harness.ui.components.HDialog("模型体检", onDismiss = { health = null },
        confirmText = "关闭", onConfirm = { health = null }) { Text(health.orEmpty(), style = t.body, color = c.text) }


    fun draft() = initial.copy(
        name = name.trim().ifBlank { "未命名" },
        protocol = protocol,
        baseUrl = dev.hoshino.bridge.normalizeProviderInput(baseUrl),
        apiKey = apiKey.trim().ifBlank { initial.apiKey },
        headers = headers.lines().filter { it.contains(':') }.map { it.substringBefore(':').trim() to it.substringAfter(':').trim() },
        enabled = enabled,
        models = models,
    )

    PageScaffold(
        if (isNew) "添加供应商" else name,
        onBack,
        actions = {
            HButton("保存", { vm.run("已保存") { upsertProvider(draft()) }; onBack() }, style = BtnStyle.Primary, compact = true)
            Spacer(Modifier.width(8.dp))
        },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            HTextField(name, { name = it }, label = "名称")
            Column {
                Text("协议", style = t.caption, color = c.text2)
                if (protocol == ProviderProtocol.OpenAIResponses) Text("仅在供应商支持 Responses 时使用。不支持时可改回 OpenAI 兼容，不会自动换协议。", style = t.caption, color = c.text3)
                Spacer(Modifier.height(6.dp))
                if (protocol == ProviderProtocol.GeminiNative) {
                    Text(protocol.label, style = t.body, color = c.text)
                } else {
                    Segmented(ProviderProtocol.entries.filter { it != ProviderProtocol.GeminiNative }, protocol,
                        { it.label }, { protocol = it }, Modifier.fillMaxWidth())
                }
            }
            HTextField(baseUrl, { baseUrl = it }, label = "Base URL", placeholder = if (protocol == ProviderProtocol.GeminiNative) dev.hoshino.bridge.GEMINI_NATIVE_URL else "https://api.example.com/v1", mono = true, keyboardType = KeyboardType.Uri)
            if (oldDefaults.isNotEmpty() && initial.id != "openai-codex")
                HButton("旧默认值改为自动（${oldDefaults.size}）", { confirmOldDefaults = true }, compact = true)
            if (!isNew) HButton("查看最近一次模型请求", {
                scope.launch {
                    health = try {
                        val result = vm.client.modelHealth(initial.id)
                        val request = result.optJSONObject("request")
                        val wire = result.optJSONObject("wire")
                        val usage = result.optJSONObject("usage")
                        if (request == null) "还没有这个供应商的请求记录。先正常发一条消息再回来查看。"
                        else buildString {
                            appendLine(request.optString("model"))
                            appendLine("实际请求协议：" + (wire?.optString("protocol") ?: "未观测到"))
                            appendLine("实际输出上限：" + if (wire?.has("maxOutput") == true && !wire.isNull("maxOutput")) wire.optString("maxOutput") else "未发送或未观测到")
                            if (wire?.optBoolean("learned") == true) appendLine("已按服务商明确返回的上限调整。")
                            appendLine("实际下发推理：" + if (wire?.isNull("effort") == false) wire.optString("effort") else "未发送或未观测到")
                            val cached = usage?.optDouble("cacheHitRatio", Double.NaN) ?: Double.NaN
                            append("本轮缓存命中：" + if (cached.isFinite()) "${(cached * 100).toInt()}%" else "服务商未报告")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                      catch (_: Exception) { "当前还不能读取模型请求，请先连接内核。" }
                }
            }, compact = true)
            HTextField(apiKey, { apiKey = it }, label = "API Key", placeholder = if (initial.apiKey.isNotBlank()) "留空保留已保存的密钥" else "sk-…", mono = true, password = true, hint = "保存在 Android Keystore，仅本机")
            HTextField(headers, { headers = it }, label = "自定义 Header", placeholder = "X-Org-Id: my-org", mono = true, singleLine = false, minLines = 2, hint = "每行一个，格式 Name: Value")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("启用", style = t.body, color = c.text, modifier = Modifier.weight(1f))
                HSettingsSwitch(enabled, { enabled = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                HButton(if (testing) "测试中…" else "测试连接", {
                    testing = true
                    testResult = null
                    scope.launch {
                        val r = try { vm.client.testProvider(draft()) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (e: Throwable) { Result.failure(e) }
                        testResult = r.fold({ true to it }, { false to (it.message ?: "失败") })
                        testing = false
                    }
                }, style = BtnStyle.Secondary, compact = true, enabled = !testing, icon = HIcons.Link)
                Spacer(Modifier.width(12.dp))
                testResult?.let { (ok, msg) ->
                    Text(msg, style = t.caption, color = if (ok) c.success else c.danger, modifier = Modifier.weight(1f))
                }
            }
        }

        SectionLabel("模型 · ${models.size}") {
            HButton(if (fetching) "拉取中…" else "从接口拉取", {
                fetching = true
                scope.launch {
                    // m2.9.5: a failed fetch used to throw out of this coroutine and crash the app.
                    try {
                        val fetched = vm.client.fetchModels(draft())
                        models = app.hoshino.harness.core.mergeRefreshedModels(models, fetched)
                        vm.toast("拉取到 ${fetched.size} 个模型")
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (e: Throwable) {
                        testResult = false to (e.message ?: "拉取模型失败")
                        vm.toast(e.message?.take(80) ?: "拉取模型失败")
                    } finally {
                        fetching = false
                    }
                }
            }, style = BtnStyle.Ghost, compact = true, enabled = !fetching, icon = HIcons.Refresh)
            HButton("手动添加", {
                editIsNew = true
                editModel = ModelInfo("", "", 128_000, 0, false, false, ReasoningEffort.Off)
            }, style = BtnStyle.Ghost, compact = true, icon = HIcons.Plus)
        }
        if (models.isEmpty()) {
            Text("还没有模型。可从接口拉取，或手动添加。", style = t.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
        } else {
            GroupCard {
                models.forEachIndexed { i, m ->
                    if (i > 0) Hairline()
                    Row(
                        Modifier.fillMaxWidth().appGlassOnly(app.hoshino.harness.ui.theme.HoshinoShapes.card).clickable { editIsNew = false; editModel = m }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(m.displayName.ifBlank { m.id }, style = t.body, color = c.text)
                            Text("${m.id} · ${formatTokens(m.contextLength)} 上下文 · 最大输出 ${if (m.maxOutput > 0) formatTokens(m.maxOutput) else "自动"}", style = t.codeSmall, color = c.text3)
                        }
                        if (m.vision) Tag("图片")
                        if (m.reasoning) {
                            Spacer(Modifier.width(4.dp)); Tag("推理 · 默认${m.defaultEffort.label}")
                        }
                        if (m.webSearchMode != "off" && m.webSearchMethod.isNotEmpty() && m.webSearchMethod != "none") {
                            Spacer(Modifier.width(4.dp)); Tag("自带联网")
                        }
                        Spacer(Modifier.width(4.dp))
                        HIcon(HIcons.ChevronRight, size = 16.dp, tint = c.text3)
                    }
                }
            }
        }
        if (!isNew) {
            Spacer(Modifier.height(24.dp))
            HButton("删除供应商", { confirmDelete = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = BtnStyle.Secondary, icon = HIcons.Trash)
        }
    }

    editModel?.let { m ->
        ModelEditSheet(
            model = m,
            isNew = editIsNew,
            showHostedSearch = protocol != ProviderProtocol.GeminiNative,
            onProbe = { id -> vm.client.probeWebSearch(draft(), id) },
            onSave = { nm ->
                models = if (editIsNew) models + nm else models.map { if (it.id == m.id) nm else it }
                editModel = null
            },
            onDelete = { models = models.filterNot { it.id == m.id }; editModel = null },
            onDismiss = { editModel = null },
        )
    }
    if (confirmDelete) {
        HDialog("删除供应商？", onDismiss = { confirmDelete = false }, confirmText = "删除", danger = true, onConfirm = {
            confirmDelete = false
            vm.run("已删除") { deleteProvider(initial.id) }
            onBack()
        }) {
            Text("「$name」及其 ${models.size} 个模型配置将被删除。", style = t.body, color = c.text2)
        }
    }
}
