package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.RunMetricsHub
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
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.workbench.UnitPrice
import app.hoshino.harness.workbench.UsageBucket
import app.hoshino.harness.workbench.UsageKey
import app.hoshino.harness.workbench.UsagePrices
import app.hoshino.harness.workbench.collectUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun TokenUsageScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val revision by RunMetricsHub.revision.collectAsState()
    val providers by Hoshino.client.providers.collectAsState()
    val pricing = remember(context) { UsagePrices(context) }
    val providerNames = remember(providers) { providers.associate { it.id to it.name } }
    val pricesRevision = remember { mutableStateOf(0) }
    var days by remember { mutableStateOf(7) }
    var dimension by remember { mutableStateOf("按天") }
    var buckets by remember { mutableStateOf<List<UsageBucket>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<UsageKey?>(null) }
    var modelsOpen by remember { mutableStateOf(false) }
    val displayed = buckets.orEmpty()
    LaunchedEffect(days, revision) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val zone = ZoneId.systemDefault()
                collectUsage(File(context.filesDir, "dsh-home/sessions"), LocalDate.now(zone).minusDays(days.toLong() - 1), zone)
            }
        }
        result.onSuccess { buckets = it; problem = null }.onFailure { problem = "部分日志暂时无法读取" }
    }
    val groups = remember(displayed, dimension, providerNames) {
        when (dimension) {
            "按供应商" -> displayed.groupBy { providerNames[it.key.provider] ?: it.key.provider }.toList().sortedByDescending { (_, rows) -> rows.sumOf { it.tokens.total } }
            "按模型" -> displayed.groupBy { "${it.key.model} · ${providerNames[it.key.provider] ?: it.key.provider}" }.toList().sortedByDescending { (_, rows) -> rows.sumOf { it.tokens.total } }
            else -> displayed.groupBy { it.day.toString() }.toList().sortedByDescending { it.first }
        }
    }
    val estimates = remember(displayed, pricesRevision.value) { displayed.associateWith { pricing.read(it.key)?.estimate(it.tokens) } }
    val configured = (displayed.map { it.key } + providers.flatMap { p -> p.models.map { UsageKey(p.id, it.id) } }).distinct()
    PageScaffold("用量与费用", onBack) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Segmented(listOf(7, 30, 90), days, { "${it}天" }, { days = it }, Modifier.fillMaxWidth())
            Segmented(listOf("按天", "按模型", "按供应商"), dimension, { it }, { dimension = it }, Modifier.fillMaxWidth())
            if (displayed.isNotEmpty()) {
                Text("${displayed.sumOf { it.tokens.total }.quantity()} tokens", style = t.headline, color = c.text)
                Text(estimateLabel(displayed, estimates), style = t.caption, color = c.text2)
            }
            HButton("设置模型单价", { modelsOpen = true }, enabled = configured.isNotEmpty())
            problem?.let { Text(it, style = t.caption, color = c.danger) }
        }
        if (buckets == null && problem == null) Text("正在读取本机会话…", modifier = Modifier.padding(20.dp), style = t.caption, color = c.text2)
        else if (displayed.isEmpty() && problem == null) EmptyState("这段时间还没有用量", subtitle = "使用支持返回用量的模型后会显示在这里。", icon = HIcons.Chart)
        if (groups.isNotEmpty()) {
            SectionLabel(dimension)
            GroupCard {
                groups.take(120).forEachIndexed { index, (title, rows) ->
                    if (index > 0) Hairline()
                    ListRow(
                        title,
                        subtitle = "输入 ${rows.sumOf { it.tokens.input }.quantity()} · 输出 ${rows.sumOf { it.tokens.output }.quantity()} · 缓存 ${rows.sumOf { it.tokens.cached + it.tokens.cacheWrite }.quantity()}",
                        value = estimateLabel(rows, estimates),
                    )
                }
            }
        }
    }
    if (modelsOpen) HSheet({ modelsOpen = false }, title = "选择模型") {
        GroupCard {
            configured.forEachIndexed { index, key ->
                if (index > 0) Hairline()
                ListRow(key.model, subtitle = providerNames[key.provider] ?: key.provider, showChevron = true, onClick = { modelsOpen = false; editing = key })
            }
        }
    }
    editing?.let { key ->
        PriceEditor(key, pricing) {
            editing = null
            pricesRevision.value++
        }
    }
}

private fun Long.quantity(): String = NumberFormat.getIntegerInstance().format(this)
private fun estimateLabel(rows: List<UsageBucket>, estimates: Map<UsageBucket, Double?>): String {
    val covered = rows.mapNotNull { estimates[it] }
    if (covered.isEmpty()) return "未设置单价"
    val incomplete = if (covered.size == rows.size) "" else " · 部分模型有单价"
    val amount = NumberFormat.getNumberInstance().apply { minimumFractionDigits = 2; maximumFractionDigits = 4 }.format(covered.sum())
    return "约 $amount 美元$incomplete"
}

@Composable
private fun PriceEditor(key: UsageKey, pricing: UsagePrices, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val price = remember(key) { pricing.read(key) }
    var input by remember { mutableStateOf(price?.input?.toString().orEmpty()) }
    var output by remember { mutableStateOf(price?.output?.toString().orEmpty()) }
    var read by remember { mutableStateOf(price?.read?.toString().orEmpty()) }
    var write by remember { mutableStateOf(price?.write?.toString().orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(value: UnitPrice?) {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { pricing.save(key, value) } }
                .onSuccess { onClose() }.onFailure { error = it.message }
        }
    }
    HSheet(onClose, title = key.model) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("按每百万 tokens 的美元价格填写。费用按当前填写的价格估算。", style = HoshinoTheme.type.caption)
            HTextField(input, { input = it }, label = "输入", keyboardType = KeyboardType.Decimal)
            HTextField(output, { output = it }, label = "输出", keyboardType = KeyboardType.Decimal)
            HTextField(read, { read = it }, label = "缓存读取（留空用输入价）", keyboardType = KeyboardType.Decimal)
            HTextField(write, { write = it }, label = "缓存写入（留空用输入价）", keyboardType = KeyboardType.Decimal)
            error?.let { Text(it, color = HoshinoTheme.colors.danger, style = HoshinoTheme.type.caption) }
            HButton("保存单价", {
                runCatching {
                    val fallback = input.toDoubleOrNull() ?: error("请输入有效的输入价")
                    fun optional(value: String): Double = if (value.isBlank()) fallback else value.toDoubleOrNull() ?: error("请输入有效的缓存单价")
                    UnitPrice(fallback, output.toDoubleOrNull() ?: error("请输入有效的输出价"), optional(read), optional(write))
                }.onSuccess(::save).onFailure { error = it.message }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = input.isNotBlank() && output.isNotBlank())
            if (price != null) HButton("移除单价", { save(null) })
        }
    }
}
