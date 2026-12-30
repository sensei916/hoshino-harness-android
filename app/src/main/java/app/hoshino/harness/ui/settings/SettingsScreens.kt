package app.hoshino.harness.ui.settings

import app.hoshino.harness.R
import app.hoshino.harness.about.InstalledVersion
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HCard
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoMark
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/** 统一收集 ConfigViewModel 的 Toast */
@Composable
fun CollectToasts(vm: ConfigViewModel) {
    val ctx = LocalContext.current
    LaunchedEffect(vm) { vm.messages.collect { toast(ctx, it) } }
}

private data class SettingsDestination(val route: String, val name: String, val terms: String)

@Composable
private fun SettingsSearch(query: String, onNavigate: (String) -> Unit) {
    val destinations = listOf(
        SettingsDestination(Routes.MODELS, stringResource(R.string.settings_models), "API 供应商 provider 模型"),
        SettingsDestination(Routes.APPEARANCE, stringResource(R.string.settings_appearance), "主题 玻璃 动效 语言 theme glass language"),
        SettingsDestination(Routes.SECURITY, stringResource(R.string.settings_security), "Shizuku 权限 审批 permission"),
        SettingsDestination(Routes.PHONE_SETUP, "设置手机操作", "无线调试 Shizuku ADB accessibility"),
        SettingsDestination(Routes.VIRTUAL_SCREEN, "虚拟屏", "后台屏 手机操作 virtual screen"),
        SettingsDestination(Routes.MCP, "MCP 服务器", "MCP 目录 插件 server"),
        SettingsDestination(Routes.EXTERNAL_EXECUTOR, "外部执行器", "电脑 执行器 远程 连接 下载 校验"),
        SettingsDestination(Routes.DEVICE_HEALTH, "设备体检", "内核 自检 修复 无线调试 连接器 崩溃"),
        SettingsDestination(Routes.CONNECTORS, "自定义连接器", "接口 OpenAPI cURL GraphQL Webhook"),
        SettingsDestination(Routes.MCP_VIEW, "MCP 实时视图", "MCP 画面 预览 viewport resource"),
        SettingsDestination(Routes.WORKFLOWS, "工具联动流程", "MCP 编排 自动化 workflow pipe"),
        SettingsDestination(Routes.LOCAL_TRIGGERS, "本机事件触发器", "通知 Wi-Fi 电量 充电 event trigger"),
        SettingsDestination(Routes.PREFERENCES, stringResource(R.string.settings_preferences), "个人 本地偏好 记忆 memory"),
        SettingsDestination(Routes.DEMONSTRATION, stringResource(R.string.settings_demonstration), "动作录制 教学 skill recorder"),
        SettingsDestination(Routes.TWEAKS, "玩机工具箱", "DPI 分辨率 冻结 应用 回滚 refresh rate"),
        SettingsDestination(Routes.TOKEN_USAGE, stringResource(R.string.settings_usage), "Token 费用 cost usage"),
        SettingsDestination(Routes.CREDENTIALS, stringResource(R.string.settings_credentials), "Token 密钥 凭据 credential"),
    )
    val words = query.trim().split(Regex("\\s+"))
    val matches = destinations.filter { row -> words.all { "${row.name} ${row.terms}".contains(it, ignoreCase = true) } }
    if (matches.isEmpty()) {
        app.hoshino.harness.ui.components.EmptyState(stringResource(R.string.settings_search_empty))
    } else {
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            matches.forEachIndexed { index, item ->
                if (index > 0) Hairline()
                ListRow(item.name, showChevron = true, onClick = { onNavigate(item.route) })
            }
        }
    }
}

@Composable
fun SettingsHomeScreen(vm: ConfigViewModel, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val kernel by vm.kernel.collectAsStateWithLifecycle()
    val startupContext=LocalContext.current
    var prewarm by remember{mutableStateOf(app.hoshino.harness.core.KernelPrewarm.enabled(startupContext))}
    var proxyText by remember{mutableStateOf(dev.hoshino.bridge.KernelNetwork.appProxy(startupContext).orEmpty())}
    var inheritProxy by remember{mutableStateOf(dev.hoshino.bridge.KernelNetwork.inheritSystemProxy(startupContext))}
    var proxySaved by remember{mutableStateOf<String?>(null)}
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    PageScaffold(stringResource(R.string.settings), onBack) settings@{
        HTextField(
            search, { search = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = stringResource(R.string.settings_search), leading = HIcons.Search
        )
        if (search.isNotBlank()) {
            SettingsSearch(search, onNavigate)
            return@settings
        }
        // m2.21：顶部品牌卡（apple.com 账户卡式）：大图标 + 名称 + 版本 + 内核状态。
        HCard(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp), onClick = { onNavigate(Routes.ABOUT) }, contentPadding = PaddingValues(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(HoshinoShapes.card).background(if (HoshinoTheme.colors.isDark) HoshinoTheme.colors.surface2 else androidx.compose.ui.graphics.Color(0xFFF2F2F7)), contentAlignment = Alignment.Center) { HoshinoMark(36.dp) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Hoshino Harness", style = HoshinoTheme.type.title, color = HoshinoTheme.colors.text)
                    Text("v${remember { InstalledVersion.of(startupContext).name }} · 内核 ${kernel.dshVersion}", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2, maxLines = 1)
                    Text("${providers.size} 个模型供应商 · 全部在本机运行", style = HoshinoTheme.type.footnote, color = HoshinoTheme.colors.text3, maxLines = 1)
                }
                HIcon(HIcons.ChevronRight, size = 16.dp, tint = HoshinoTheme.colors.text3)
            }
        }
        SectionLabel(stringResource(R.string.settings_general))
        GroupCard {
            ListRow("M2 · 自由配置", icon = HIcons.Sparkle, subtitle = "审批、模式、提示词、DSL、源码更新", showChevron = true, onClick = { onNavigate(Routes.M2) })
            Hairline()
            ListRow(stringResource(R.string.settings_appearance), icon = HIcons.Palette, subtitle = stringResource(R.string.settings_appearance_detail), showChevron = true, onClick = { onNavigate(Routes.APPEARANCE) })
            Hairline()
            ListRow(stringResource(R.string.settings_models), icon = HIcons.Cpu, value = "${providers.size} 个供应商", showChevron = true, onClick = { onNavigate(Routes.MODELS) })
            Hairline()
            ListRow(stringResource(R.string.settings_presets), icon = HIcons.Sparkle, subtitle = "Standard / PTC / Minimal / Creator", showChevron = true, onClick = { onNavigate(Routes.PRESETS) })
        }
        SectionLabel(stringResource(R.string.settings_workspace))
        GroupCard {
            ListRow(stringResource(R.string.settings_trackers), icon = HIcons.Chart, showChevron = true, onClick = { onNavigate(Routes.WORKBENCH) })
            Hairline()
            ListRow(stringResource(R.string.settings_demonstration), icon = HIcons.Edit, showChevron = true, onClick = { onNavigate(Routes.DEMONSTRATION) })
            Hairline()
            ListRow(stringResource(R.string.settings_preferences), icon = HIcons.Edit, showChevron = true, onClick = { onNavigate(Routes.PREFERENCES) })
            Hairline()
            ListRow(stringResource(R.string.settings_usage), icon = HIcons.Chart, showChevron = true, onClick = { onNavigate(Routes.TOKEN_USAGE) })
            Hairline()
            ListRow(stringResource(R.string.settings_device_usage), icon = HIcons.Clock, showChevron = true, onClick = { onNavigate(Routes.DEVICE_USAGE) })
            Hairline()
            ListRow(stringResource(R.string.settings_assistant), icon = HIcons.Eye, showChevron = true, onClick = { onNavigate(Routes.ASSISTANT) })
        }
        // m2.32：Ultra 推理 = Max + 主代理派子代理并行；这里定并发上限与子代理保底等级（输入栏滑块选 Ultra 时生效）。
        SectionLabel("推理等级 · Ultra")
        val reasoningPrefs = remember { app.hoshino.harness.core.ReasoningPrefs(startupContext) }
        var ultra by remember { mutableStateOf(reasoningPrefs.ultra()) }
        GroupCard {
            ListRow("子代理并发上限", subtitle = "Ultra 下同时运行的子代理数（1–5）；越多越快，也越费 token")
            Segmented((1..5).toList(), ultra.concurrency, { "$it" }, { n -> ultra = ultra.copy(concurrency = n); reasoningPrefs.setUltra(ultra) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
            Hairline()
            ListRow("子代理保底推理等级", subtitle = "子代理不低于这一档；模型不支持推理参数时用深度思考提示词保底")
            Segmented(app.hoshino.harness.core.SubagentFloor.entries, ultra.floor, { it.label }, { f -> ultra = ultra.copy(floor = f); reasoningPrefs.setUltra(ultra) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        SectionLabel("内核常驻")
        GroupCard{ListRow("开机与更新后预热",subtitle="后台保留本地内核，重新打开立即连接",trailing={HSettingsSwitch(prewarm,{value->prewarm=value;app.hoshino.harness.core.KernelPrewarm.set(startupContext,value)},modifier=Modifier.semantics { contentDescription="开机与更新后预热" })})}
        SectionLabel("网络与代理")
        GroupCard{
            Column(Modifier.padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                HTextField(proxyText,{proxyText=it;proxySaved=null},label="应用内代理（可选）",placeholder="http://127.0.0.1:7890",mono=true,
                    // m2.25：占位只放一个短示例（m2.23 两个地址拼在一行，窄屏被截断）；socks5 写法放到说明里。
                    hint=proxySaved ?: "留空即直连。也可填 socks5://127.0.0.1:7891。对话请求走 HTTP 代理；SOCKS5 只对 shell 工具生效。国内直连失败时可换中转站或填代理。")
                HButton("保存（重启内核后生效）",{
                    val normalized=dev.hoshino.bridge.KernelNetwork.normalizeProxy(proxyText)
                    if(proxyText.isNotBlank()&&normalized==null)proxySaved="格式不对：需要 http://主机:端口 或 socks5://主机:端口"
                    else{dev.hoshino.bridge.KernelNetwork.setProxy(startupContext,normalized,inheritProxy);proxySaved="已保存，重启应用或内核后生效"}
                },compact=true)
            }
            Hairline()
            ListRow("继承系统代理",subtitle="未填应用内代理时，使用 Wi-Fi/系统设置里的 HTTP 代理",trailing={HSettingsSwitch(inheritProxy,{value->inheritProxy=value;dev.hoshino.bridge.KernelNetwork.setProxy(startupContext,dev.hoshino.bridge.KernelNetwork.normalizeProxy(dev.hoshino.bridge.KernelNetwork.appProxy(startupContext)),value)})})
        }
        SectionLabel("权限与系统")
        GroupCard {
            ListRow(stringResource(R.string.settings_security), icon = HIcons.Shield, value = "Shizuku · ${shizuku.label}", showChevron = true, onClick = { onNavigate(Routes.SECURITY) })
            Hairline()
            ListRow(stringResource(R.string.settings_phone), icon = HIcons.Phone, subtitle = "文件、通知、无障碍、截图、悬浮窗", showChevron = true, onClick = { onNavigate(Routes.PHONE) })
            ListRow("设置手机操作", icon = HIcons.Phone, subtitle = "让 Hoshino 在后台屏上替你操作 App（无线调试/Shizuku、无障碍、开源 OCR）", showChevron = true, onClick = { onNavigate(Routes.PHONE_SETUP) })
            ListRow("虚拟屏", icon = HIcons.Eye, subtitle = "在应用内查看和操作后台屏：缩放、平移、点按输入、接管", showChevron = true, onClick = { onNavigate(Routes.VIRTUAL_SCREEN) })
            ListRow("App 经验库", icon = HIcons.Layers, subtitle = "AI 操作各 App 时自动沉淀的经验：可查看、删除", showChevron = true, onClick = { onNavigate(Routes.APP_KNOWLEDGE) })
            BallModeRow()
            Hairline()
            ListRow("玩机工具箱", icon = HIcons.Wrench, subtitle = "冻结 / 解冻应用、锁屏自动冻结、禁止后台、卸载系统应用、DPI 与动画（免 root）", showChevron = true, onClick = { onNavigate(Routes.TWEAKS) })
            Hairline()
            ListRow(stringResource(R.string.settings_kernel), icon = HIcons.Bolt, value = kernel.dshVersion, showChevron = true, onClick = { onNavigate(Routes.KERNEL) })
            ListRow("Codex App Server / 外部执行器", icon = HIcons.Terminal, subtitle = "开放 B 模式：6 项门禁校验、会话内核切换、本机或 wss:// 连接（不加审批）", showChevron = true, onClick = { onNavigate(Routes.EXTERNAL_EXECUTOR) })
        }
        SectionLabel("数据")
        GroupCard {
            ListRow(stringResource(R.string.settings_data), icon = HIcons.Database, showChevron = true, onClick = { onNavigate(Routes.DATA) })
            Hairline()
            ListRow(stringResource(R.string.settings_credentials), icon = HIcons.Key, showChevron = true, onClick = { onNavigate(Routes.CREDENTIALS) })
        }
        FrameMeasurementRow()
        SectionLabel("其他")
        GroupCard {
            ListRow(stringResource(R.string.settings_feedback), icon = HIcons.Message, value = "/feedback", showChevron = true, onClick = { onNavigate(Routes.FEEDBACK) })
            Hairline()
            ListRow(stringResource(R.string.settings_about), icon = HIcons.Info, value = "v${remember { InstalledVersion.of(startupContext).name }}", showChevron = true, onClick = { onNavigate(Routes.ABOUT) })
        }
    }
}
