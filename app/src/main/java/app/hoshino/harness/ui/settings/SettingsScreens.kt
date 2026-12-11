package app.hoshino.harness.ui.settings

import app.hoshino.harness.ui.chat.ChatDisplayPrefs
import app.hoshino.harness.R
import app.hoshino.harness.about.AppUpdates
import app.hoshino.harness.about.HoshinoRepo
import app.hoshino.harness.about.InstalledVersion
import app.hoshino.harness.about.ReleaseInfo
import app.hoshino.harness.about.UpdateUi
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.ApprovalPolicy
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.AppViewModel
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.AppearanceMotionPreview
import app.hoshino.harness.ui.components.HCard
import app.hoshino.harness.ui.components.IconTile
import app.hoshino.harness.ui.components.tileTint
import app.hoshino.harness.ui.theme.appear
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoMark
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.permission.FullAccessRiskDialog
import app.hoshino.harness.ui.permission.ShizukuGuide
import app.hoshino.harness.ui.permission.ShizukuStatusPill
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.MotionLevel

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
            ListRow("外部执行器", icon = HIcons.Terminal, subtitle = "可选：把任务交给你电脑或本机上运行的执行器（默认关闭）", showChevron = true, onClick = { onNavigate(Routes.EXTERNAL_EXECUTOR) })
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

@Composable
fun AppearanceScreen(app: AppViewModel, onBack: () -> Unit) {
    val prefs by app.prefs.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val context = LocalContext.current
    PageScaffold(stringResource(R.string.settings_appearance), onBack) {
        SectionLabel(stringResource(R.string.appearance_style))
        val originalLabel = stringResource(R.string.appearance_style_original)
        val glassLabel = stringResource(R.string.appearance_style_glass)
        Segmented(
            options = ThemeStyle.entries,
            selected = prefs.themeStyle,
            label = { if (it == ThemeStyle.Glass) glassLabel else originalLabel },
            onSelect = app::setThemeStyle,
            liquidSelection = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Text(
            stringResource(R.string.appearance_style_hint),
            style = t.caption,
            color = c.text2,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
        SectionLabel(stringResource(R.string.appearance_motion))
        Segmented(
            options = MotionLevel.entries,
            selected = prefs.motion,
            label = { it.label },
            onSelect = { app.setMotion(it) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        val effective = HoshinoTheme.motion
        Text(
            when {
                effective != prefs.motion && effective == MotionLevel.Off -> "系统已开启「移除动画」，动效全部关闭。"
                effective != prefs.motion -> "AI 已通过界面定制把动效设为「${effective.label}」（tokens.motion），回滚界面定制即可恢复这里的设置。"
                else -> "页面推入、卡片按压回弹、消息淡入上移、空状态浮动。「关闭」最省电，也适合晕动症；系统「移除动画」时自动关闭。AI 可通过界面定制设置 tokens.motion。"
            },
            style = t.caption, color = c.text2, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
        if (HoshinoTheme.ambientGlass) AppearanceMotionPreview(Modifier.padding(horizontal = 16.dp))
        else Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(3) { i ->
                HCard(Modifier.weight(1f).appear(i, key = "motion-${prefs.motion}"), onClick = {}, contentPadding = PaddingValues(12.dp)) {
                    IconTile(listOf(HIcons.Sparkle, HIcons.Palette, HIcons.Bolt)[i], tileTint("preview$i"), size = 28.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(listOf("按一下", "试试", "回弹")[i], style = t.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.text)
                }
            }
        }
        SectionLabel(stringResource(R.string.appearance_theme))
        Segmented(
            options = ThemeMode.entries,
            selected = prefs.themeMode,
            label = { it.label },
            onSelect = { app.setTheme(it) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        SectionLabel(stringResource(R.string.appearance_font_size, (15 * prefs.bodyScale).toInt()))
        Column(Modifier.padding(horizontal = 20.dp)) {
            HSettingsSlider(prefs.bodyScale, { app.setBodyScale(it) }, 0.87f..1.2f, steps = 3)
            Text(stringResource(R.string.appearance_text_preview), style = t.body, color = c.text)
        }
        SectionLabel(stringResource(R.string.appearance_code_size, (13 * prefs.codeScale).toInt()))
        Column(Modifier.padding(horizontal = 20.dp)) {
            HSettingsSlider(prefs.codeScale, { app.setCodeScale(it) }, 0.85f..1.3f, steps = 3)
            Text(stringResource(R.string.appearance_code_preview), style = t.code, color = c.text)
        }
        SectionLabel(stringResource(R.string.language_section))
        Segmented(
            options = listOf("简体中文", "English"),
            selected = prefs.language,
            label = { it },
            onSelect = { if (app.setLanguage(it)) (context as? android.app.Activity)?.recreate() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
    }
}

@Composable
fun SecurityScreen(vm: ConfigViewModel, app: AppViewModel, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val prefs by app.prefs.collectAsStateWithLifecycle()
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val kernel by vm.kernel.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var risk by remember { mutableStateOf(false) }
    PageScaffold("权限与安全", onBack) {
        SectionLabel("新会话默认权限档")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PermissionTier.entries.forEach { tier ->
                val available=tier in vm.client.supportedPermissionTiers
                val selected=prefs.defaultTier.takeIf { it in vm.client.supportedPermissionTiers } ?: PermissionTier.WorkspaceWrite
                val sel = selected == tier
                Row(
                    Modifier.fillMaxWidth().hairlineCard(if (sel) c.accentSoft else c.surface, if (sel) c.accent else c.line)
                        .clickable(enabled=available) { if (tier == PermissionTier.FullAccess && !sel) risk = true else app.setDefaultTier(tier) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(tier.label, style = t.bodyMedium, color = if (tier == PermissionTier.FullAccess) c.danger else c.text)
                        Text(tier.description, style = t.caption, color = c.text2)
                        if(!available)Tag("即将支持")
                    }
                    if (sel) HIcon(HIcons.Check, size = 18.dp, tint = c.accent)
                }
            }
        }
        SectionLabel("审批策略（工作区内修改档）")
        GroupCard {
            ApprovalPolicy.entries.forEachIndexed { i, p ->
                if (i > 0) Hairline()
                ListRow(
                    p.label, subtitle = p.description, onClick = { app.setApprovalPolicy(p) },
                    trailing = { if (prefs.approvalPolicy == p) HIcon(HIcons.Check, size = 18.dp, tint = c.accent) },
                )
            }
        }
        SectionLabel("完全访问的系统执行（Shizuku 或 内置无线调试助手，二选一）")
        GroupCard {
            ListRow("内置无线调试助手", icon = HIcons.Phone, subtitle = "不用装 Shizuku：在 设置手机操作 里配对一次即可", showChevron = true, onClick = { onNavigate(Routes.PHONE_SETUP) })
            ListRow("Shizuku 状态与引导（可选）", icon = HIcons.Bolt, showChevron = true, onClick = { onNavigate(Routes.SHIZUKU) }, trailing = { ShizukuStatusPill(shizuku) })
        }
        SectionLabel("沙箱后端")
        GroupCard {
            ListRow(
                kernel.sandbox, icon = HIcons.Terminal, subtitle = "bash 在 proot 中运行；system_shell 经 Shizuku 或 内置无线调试助手使用真实 ADB 权限，仍需审批",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(if (kernel.sandboxReady) c.success else c.warning, size = 6.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(if (kernel.sandboxReady) "就绪" else "未就绪", style = t.caption, color = c.text2)
                    }
                },
            )
        }
    }
    if (risk) {
        FullAccessRiskDialog(onConfirm = { risk = false; app.setDefaultTier(PermissionTier.FullAccess) }, onDismiss = { risk = false })
    }
}

@Composable
fun ShizukuScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val shizuku by vm.shizuku.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    PageScaffold("Shizuku", onBack) {
        Text(
            "Shizuku 是可选的：完全访问会话的 system_shell 可经 Shizuku 或 内置无线调试助手（设置 → 设置手机操作）使用真实 ADB 权限。打开/操作 App 走手机操作，不需要 Shizuku。普通 bash 和文件工具仍在私有工作区中，系统命令继续走审批。",
            style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(20.dp),
        )
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().hairlineCard(c.surface, c.line).padding(16.dp)) {
            ShizukuGuide(
                shizuku,
                onRefresh = { vm.run { refreshShizuku() } },
                onRequest = { vm.run { requestShizukuPermission() } },
            )
        }
    }
}

@Composable
fun PhoneCapabilitiesScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val caps by vm.phoneCapabilities.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    CollectToasts(vm)
    PageScaffold("手机能力", onBack) {
        Text("让 Agent 使用手机的系统能力。每项都需要你在系统设置中单独授权。", style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(20.dp))
        GroupCard {
            caps.forEachIndexed { i, cap ->
                if (i > 0) Hairline()
                ListRow(
                    cap.name, subtitle = cap.description,
                    trailing = {
                        if (cap.granted) Tag("已授权", color = c.success)
                        else HButton("去授权", { vm.run("已授权（模拟）") { requestCapability(cap.id) } }, style = BtnStyle.Secondary, compact = true)
                    },
                )
            }
        }
    }
}

@Composable
fun KernelScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val kernel by vm.kernel.collectAsStateWithLifecycle()
    val restart by vm.restartRequired.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var logs by remember { mutableStateOf<List<String>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var snapshots by remember { mutableStateOf<List<String>?>(null) }
    var restore by remember { mutableStateOf<String?>(null) }
    CollectToasts(vm)
    PageScaffold("内核", onBack) {
        SectionLabel("dsh 内核 · headless")
        GroupCard {
            ListRow("dsh 版本", value = kernel.dshVersion, trailing = { Tag("已锁定") })
            Hairline()
            ListRow("Node 运行时", value = kernel.nodeVersion)
            Hairline()
            ListRow("状态", trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (label, tone) = kernelStatusLabel(kernel.running, kernel.phase)
                    StatusDot(when (tone) { 0 -> c.success; 1 -> c.warning; 2 -> c.danger; else -> c.text3 }, size = 6.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(label, style = HoshinoTheme.type.caption, color = c.text2)
                }
            })
            Hairline()
            ListRow("沙箱", value = kernel.sandbox)
        }
        if (restart) {
            Text("插件或配置已变更，需要重启内核才能生效。", style = HoshinoTheme.type.caption, color = c.warning, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }
        KernelStartupSection(vm.client as? app.hoshino.harness.core.DshHarnessClient)
        Spacer(Modifier.height(16.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HButton("重启内核", { confirm = true }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, icon = HIcons.Refresh)
            HButton("查看日志", { vm.run { logs = kernelLogs() } }, Modifier.fillMaxWidth(), style = BtnStyle.Secondary, icon = HIcons.ListIcon)
            HButton("配置快照与回滚", {vm.run{snapshots=configurationSnapshots()}},Modifier.fillMaxWidth(),style=BtnStyle.Secondary,icon=HIcons.Refresh,enabled=vm.client.configurationRollbackSupported)
        }
    }
    if (confirm) {
        HDialog("重启内核？", onDismiss = { confirm = false }, confirmText = "重启", onConfirm = { confirm = false; vm.run("内核已重启") { restartKernel() } }) {
            Text("正在运行的会话会被中断。", style = HoshinoTheme.type.body, color = c.text2)
        }
    }
    logs?.let { l ->
        HSheet(onDismiss = { logs = null }, title = "内核日志") {
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(HoshinoShapes.card).background(c.surface2).padding(12.dp)) {
                l.forEach { Text(it, style = HoshinoTheme.type.codeSmall, color = c.text) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    snapshots?.let{items->
        HSheet(onDismiss={snapshots=null},title="配置快照（最近 20 份）") {
            Text("恢复公开配置、用户插件、技能与 UI 覆盖。会话和凭据独立保存。",style=HoshinoTheme.type.caption,color=c.text3,modifier=Modifier.padding(16.dp))
            Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
                if(items.isEmpty())Text("尚无配置快照",style=HoshinoTheme.type.body,color=c.text2,modifier=Modifier.padding(20.dp))
                items.forEach{id->ListRow("恢复此快照",subtitle=id,onClick={restore=id;snapshots=null});Hairline()}
            }
        }
    }
    restore?.let{id->
        HDialog("恢复配置快照？",onDismiss={restore=null},confirmText="恢复",danger=true,onConfirm={restore=null;vm.run("配置快照已恢复"){rollbackConfiguration(id)}}) {
            Text("将以所选快照恢复配置及用户扩展：$id",style=HoshinoTheme.type.body,color=c.text2)
        }
    }
}

@Composable
fun DataPrivacyScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    var confirmClear by remember { mutableStateOf(false) }
    CollectToasts(vm)
    PageScaffold("数据与隐私", onBack) {
        SectionLabel("存储")
        GroupCard {
            ListRow("会话存储位置", subtitle = "/data/data/app.hoshino.harness/files/dsh/sessions.db")
            Hairline()
            ListRow("会话数", value = "${sessions.size}")
        }
        SectionLabel("导出与清除")
        GroupCard {
            ListRow("导出全部会话", icon = HIcons.Download, onClick = { vm.toast("已导出到 /storage/emulated/0/Download/Hoshino/all-sessions.zip（模拟）") })
            Hairline()
            ListRow("清除全部数据", icon = HIcons.Trash, titleColor = c.danger, onClick = { confirmClear = true })
        }
        Text(
            "Hoshino Harness 不收集任何遥测。模型请求只发往你配置的供应商，API Key 保存在 Android Keystore，仅存于本机。",
            style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(20.dp),
        )
    }
    if (confirmClear) {
        HDialog("清除全部数据？", onDismiss = { confirmClear = false }, confirmText = "清除", danger = true, onConfirm = {
            confirmClear = false
            vm.run("已清除（模拟）") { this.sessions.value.forEach { deleteSession(it.id) } }
        }) {
            Text("将删除所有会话、轨迹、供应商与凭据，且无法恢复。", style = HoshinoTheme.type.body, color = c.text2)
        }
    }
}

@Composable
fun CredentialsScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val providers by vm.providers.collectAsStateWithLifecycle()
    val mcp by vm.mcpServers.collectAsStateWithLifecycle()
    val c = HoshinoTheme.colors
    CollectToasts(vm)
    PageScaffold("凭据管理", onBack) {
        Text("所有凭据经 Android Keystore 加密，仅保存在本机。", style = HoshinoTheme.type.caption, color = c.text2, modifier = Modifier.padding(20.dp))
        SectionLabel("模型供应商 API Key")
        if (providers.isEmpty()) {
            Text("暂无", style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(horizontal = 20.dp))
        } else GroupCard {
            providers.forEachIndexed { i, p ->
                if (i > 0) Hairline()
                ListRow(
                    p.name, subtitle = if (p.apiKey.isBlank()) "未设置" else "••••" + p.apiKey.takeLast(4), icon = HIcons.Key,
                    trailing = {
                        HButton("清除", { vm.run("已清除 ${p.name} 的 Key") { upsertProvider(p.copy(apiKey = "")) } }, style = BtnStyle.Ghost, compact = true)
                    },
                )
            }
        }
        SectionLabel("MCP Token / 环境变量")
        GroupCard {
            mcp.forEachIndexed { i, m ->
                if (i > 0) Hairline()
                ListRow(m.name, subtitle = m.env.ifBlank { "无" }, icon = HIcons.Server)
            }
        }
    }
}

@Composable
fun FeedbackScreen(vm: ConfigViewModel, onBack: () -> Unit) {
    val c = HoshinoTheme.colors
    var text by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf(true) }
    var kind by remember { mutableStateOf("问题") }
    CollectToasts(vm)
    PageScaffold("反馈", onBack, subtitle = "/feedback") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Segmented(listOf("问题", "建议", "其他"), kind, { it }, { kind = it }, Modifier.fillMaxWidth())
            HTextField(text, { text = it }, label = "描述", placeholder = "发生了什么？期望是什么？", singleLine = false, minLines = 6)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("附带内核日志", style = HoshinoTheme.type.body, color = c.text)
                    Text("不包含 API Key 与会话内容", style = HoshinoTheme.type.caption, color = c.text3)
                }
                HSettingsSwitch(logs, { logs = it })
            }
            HButton("提交", { vm.toast("感谢反馈（模拟提交）"); text = ""; onBack() }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = text.isNotBlank())
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val updates = remember { AppUpdates.get(context) }
    val version = remember { updates.installed }
    val update by updates.state.collectAsStateWithLifecycle()
    PageScaffold("关于", onBack) {
        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            HoshinoMark(64.dp)
            Spacer(Modifier.height(16.dp))
            Text("Hoshino Harness", style = t.headline, color = c.text)
            Text("版本 ${version.label}", style = t.caption, color = c.text3)
        }
        GroupCard {
            UpdateRows(update, onCheck = updates::check, onInstall = updates::downloadAndInstall, onOpen = { uri.openUri(it) })
        }
        Spacer(Modifier.height(12.dp))
        GroupCard {
            ListRow("开源许可", value = "MIT")
            Hairline()
            ListRow("GitHub", icon = HIcons.Link, showChevron = true, onClick = { uri.openUri(HoshinoRepo.PAGE) })
            Hairline()
            ListRow("第三方许可", subtitle = "Jetpack Compose、Kotlin Coroutines、Shizuku API、Mika（Apache-2.0）等", showChevron = false)
        }
        RunStatsEntry()
        CrashLogEntry()
        Spacer(Modifier.heightIn(min = 24.dp))
    }
}

/** 关于页的检查更新区：检查 → 发现新版本（按 versionCode）→ 下载 → 核对 → 交给系统安装器。 */
@Composable
private fun UpdateRows(state: UpdateUi, onCheck: () -> Unit, onInstall: (ReleaseInfo) -> Unit, onOpen: (String) -> Unit) {
    val busy = state is UpdateUi.Checking || state is UpdateUi.Downloading || state is UpdateUi.Verifying
    val status = when (state) {
        UpdateUi.Idle -> null
        UpdateUi.Checking -> "正在读取 GitHub Releases…"
        is UpdateUi.UpToDate -> "已是最新版本"
        is UpdateUi.Available -> "发现新版本"
        is UpdateUi.Downloading -> "下载中 ${state.percent}%"
        is UpdateUi.Verifying -> "正在核对安装包…"
        is UpdateUi.HandedToInstaller -> "已核对通过，请在系统安装界面确认"
        is UpdateUi.Failed -> "未完成"
    }
    ListRow("检查更新", subtitle = "读取本仓库 GitHub Releases（含预发布）", value = status, onClick = if (busy) null else onCheck)
    val release = when (state) {
        is UpdateUi.Available -> state.release
        is UpdateUi.Downloading -> state.release
        is UpdateUi.Verifying -> state.release
        is UpdateUi.HandedToInstaller -> state.release
        is UpdateUi.Failed -> state.release
        else -> null
    }
    if (release != null) {
        Hairline()
        val size = "%.1f MB".format(release.apkSize / 1_000_000.0)
        val retry = state is UpdateUi.Failed
        val action: (@Composable RowScope.() -> Unit)? = if (state is UpdateUi.Available || retry) {
            { HButton(if (retry) "重试" else "下载并安装", { onInstall(release) }, style = BtnStyle.Primary, compact = true) }
        } else null
        ListRow(
            release.name,
            subtitle = "versionCode ${release.versionCode}${if (release.prerelease) " · 预发布" else ""} · ${release.apkName} · $size",
            onClick = { onOpen(release.pageUrl) },
            trailing = action,
        )
    }
    if (state is UpdateUi.Failed) {
        Hairline()
        Text(state.message, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.danger, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}


/** m2.11：悬浮球 智能 / 常驻 / 关闭，一处切换即时生效（也可在下拉快捷开关里切）。 */
@Composable
fun BallModeRow() {
    val context = LocalContext.current
    val setting = remember { app.hoshino.harness.phone.PhoneBallMode.of(context) }
    val mode by setting.mode.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text("桌面悬浮球", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.body, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text)
        Text(mode.hint, style = app.hoshino.harness.ui.theme.HoshinoTheme.type.caption, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text2, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        Segmented(app.hoshino.harness.phone.BallMode.entries, mode, { it.label }, { setting.set(it) }, Modifier.fillMaxWidth())
        // m2.12：淡出后缩进屏幕边只露半个球，不挡 App 的返回键/侧边按钮；需要你时自动完整弹出
        val tuck = remember { app.hoshino.harness.phone.PhoneBallTuck.of(context) }
        val tucked by tuck.on.collectAsStateWithLifecycle()
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("吸边半隐藏", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.body, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text)
                Text("不碰它 3 秒后缩进屏幕边，只露半个；球上显示已做步数", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.caption, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text2)
            }
            HSettingsSwitch(tucked, { tuck.set(it) }, enabled = mode != app.hoshino.harness.phone.BallMode.Off)
        }
    }
}

/**
 * m2.25：内核状态文字 + 色调（0 成功 / 1 进行中 / 2 出错 / 3 未运行）。m2.23 前不论内核是没启动还是在重启，一律显示「重启中…」。
 */
internal fun kernelStatusLabel(running: Boolean, phase: String): Pair<String, Int> = when {
    running -> "运行中" to 0
    phase == "启动中" -> "启动中…" to 1
    phase == "重新连接" -> "重新连接中…" to 1
    phase == "崩溃" -> "已退出，正在自动重启" to 2
    else -> "未运行" to 3
}
