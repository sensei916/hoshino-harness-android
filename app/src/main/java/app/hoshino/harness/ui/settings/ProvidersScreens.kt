package app.hoshino.harness.ui.settings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ModelRouting
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.chat.ModelPickerSheet
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.EmptyState
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

/** 设置 → 模型：供应商列表 + 多模型路由 */
@Composable
fun ModelsScreen(vm: ConfigViewModel, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val routing by vm.routing.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var catalog by remember { mutableStateOf(false) }
    var routeSlot by remember { mutableStateOf<Int?>(null) }
    CollectToasts(vm)

    fun label(ref: ModelRef?): String {
        if (ref == null) return "未选择"
        val p = providers.firstOrNull { it.id == ref.providerId } ?: return "未选择"
        val m = p.models.firstOrNull { it.id == ref.modelId } ?: return "未选择"
        return "${m.displayName} · ${p.name}"
    }

    PageScaffold("模型", onBack, actions = { IconBtn(HIcons.Plus, "添加供应商", { catalog = true }) }) {
        AccountSignInSection()
        ChatGptSubscription()
        SectionLabel("供应商")
        if (providers.isEmpty()) {
            EmptyState("还没有模型供应商", subtitle = "添加一个供应商，再为它配置一个或多个模型", icon = HIcons.Cpu)
            HButton("添加模型供应商", { catalog = true }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = BtnStyle.Primary, icon = HIcons.Plus)
        } else {
            GroupCard {
                providers.forEachIndexed { i, p ->
                    if (i > 0) Hairline()
                    ListRow(
                        p.name,
                        subtitle = "${p.protocol.label} · ${p.models.size} 个模型",
                        icon = HIcons.Cpu,
                        onClick = { onNavigate(Routes.provider(p.id)) },
                        trailing = { HSettingsSwitch(p.enabled, { on -> vm.run { setProviderEnabled(p.id, on) } }) },
                    )
                }
            }
        }
        SectionLabel("多模型路由")
        GroupCard {
            listOf("主对话模型", "子代理模型", "压缩 / 标题模型", "视觉模型").forEachIndexed { i, name ->
                if (i > 0) Hairline()
                val ref = when (i) {
                    0 -> routing.main
                    1 -> routing.subagent
                    2 -> routing.compact
                    else -> routing.vision
                }
                ListRow(name, value = label(ref), showChevron = true, onClick = { routeSlot = i })
            }
        }
        SectionLabel("语音转文字")
        GroupCard {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val voice = remember { app.hoshino.harness.voice.VoiceInput.of(ctx) }
            val speech by voice.settings.choice.collectAsStateWithLifecycle()
            val silent by voice.settings.systemSilent.collectAsStateWithLifecycle()
            val summary = remember(speech, silent, providers) { speechSummary(speech, voice.capability(), voice.endpoints(keys = false)) }
            ListRow("按住说话用的模型", value = summary, icon = HIcons.Mic, showChevron = true, onClick = { onNavigate(Routes.SPEECH) })
        }
        Text("每个模型的默认推理等级在供应商详情中设置；输入框中可临时切换。", style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(20.dp))
    }

    if (catalog) {
        HSheet(onDismiss = { catalog = false }, title = "添加供应商") {
            var query by remember { mutableStateOf("") }
            HTextField(query, { query = it }, Modifier.padding(horizontal = 20.dp), label = "搜索供应商")
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                vm.client.catalog.filter { it.name.contains(query, ignoreCase = true) || it.id.contains(query, ignoreCase = true) }.forEach { cp ->
                    ListRow(
                        cp.name,
                        subtitle = if (cp.baseUrl.isBlank()) "自定义 Base URL" else "${cp.protocol.label} · ${cp.baseUrl}",
                        showChevron = true,
                        onClick = {
                            catalog = false
                            val nativeId = dev.hoshino.bridge.GEMINI_ROUTE_ID
                            val nativeExists = cp.protocol == ProviderProtocol.GeminiNative && providers.any { it.id == nativeId }
                            onNavigate(if (nativeExists) Routes.provider(nativeId) else Routes.newProvider(cp.id))
                        },
                    )
                }
            }
        }
    }
    routeSlot?.let { slot ->
        val cur = when (slot) {
            0 -> routing.main
            1 -> routing.subagent
            2 -> routing.compact
            else -> routing.vision
        }
        ModelPickerSheet(
            providers = providers,
            selected = cur,
            effort = ReasoningEffort.Off,
            onPick = { ref ->
                val r: ModelRouting = when (slot) {
                    0 -> routing.copy(main = ref)
                    1 -> routing.copy(subagent = ref)
                    2 -> routing.copy(compact = ref)
                    else -> routing.copy(vision = ref)
                }
                vm.run { setRouting(r) }
                routeSlot = null
            },
            onEffort = {},
            onAddProvider = { routeSlot = null; catalog = true },
            onDismiss = { routeSlot = null },
            title = "选择模型",
            showEffort = false,
        )
    }
}
