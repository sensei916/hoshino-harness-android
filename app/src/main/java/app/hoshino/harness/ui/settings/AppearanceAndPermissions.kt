package app.hoshino.harness.ui.settings

import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.foundation.layout.size
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.StatusDot
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.hairlineCard
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.permission.FullAccessRiskDialog
import app.hoshino.harness.ui.permission.ShizukuGuide
import app.hoshino.harness.ui.permission.ShizukuStatusPill
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.MotionLevel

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
