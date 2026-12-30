@file:JvmName("ChatScreenKt")
@file:JvmMultifileClass

package app.hoshino.harness.ui.chat

import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.hoshino.harness.ui.theme.appear
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoMark
import app.hoshino.harness.ui.components.Pill
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Hero(
    customization: app.hoshino.harness.core.UiCustomization,
    onCustomPrompt: (String)->Unit,
    workspaces: List<Pair<String, String>>,
    selectedWorkspace: String,
    onSelectWorkspace: (String) -> Unit,
    onAddWorkspace: () -> Unit,
    composer: @Composable () -> Unit,
    onChip: (Int) -> Unit,
) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    // m2.21 空状态（Mika ChatEmptyState + apple.com 首屏）：发光的星标、按时段问候的大标题（Apple Intelligence 式渐变字）、
    // 一句副标题、输入框、四张建议卡依次淡入上移。
    val greeting = remember { heroGreeting(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(40.dp))
        Box(Modifier.size(88.dp).appear(0), contentAlignment = Alignment.Center) {
            // m2.29：去掉呼吸光晕与阴影（不做华丽渐变）：白卡细描边托住标志。
            val markShape = RoundedCornerShape(20.dp)
            Box(
                Modifier.size(68.dp).chatGlass(
                    markShape, c.accent.copy(alpha = 0.20f), emphasized = true,
                    original = Modifier.clip(markShape).background(c.surface).border(androidx.compose.ui.unit.Dp.Hairline, c.edge, markShape),
                ),
                contentAlignment = Alignment.Center,
            ) {
                HoshinoMark(44.dp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            greeting,
            style = HoshinoTheme.type.largeTitle, color = c.text,
            textAlign = TextAlign.Center,
            modifier = Modifier.appear(1).semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(customization.tagline ?: stringResource(R.string.hero_title), style = HoshinoTheme.type.headline.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.text2, textAlign = TextAlign.Center, modifier = Modifier.appear(2))
        Spacer(Modifier.height(18.dp))
        Box(Modifier.appear(3)) {
            var open by remember { mutableStateOf(false) }
            Pill(
                workspaces.firstOrNull { it.first == selectedWorkspace }?.second ?: stringResource(R.string.pick_workspace),
                icon = HIcons.Folder,
                trailing = HIcons.ChevronDown,
                onClick = { open = true },
            )
            HDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                workspaces.forEach { (id, name) ->
                    DropdownMenuItem(
                        text = { Text(name, style = HoshinoTheme.type.body, color = c.text) },
                        leadingIcon = { HIcon(HIcons.Folder, size = 18.dp) },
                        trailingIcon = { if (id == selectedWorkspace) HIcon(HIcons.Check, size = 16.dp, tint = c.accent) },
                        onClick = { open = false; onSelectWorkspace(id) },
                    )
                }
                Hairline()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_workspace_ellipsis), style = HoshinoTheme.type.body, color = c.text) },
                    leadingIcon = { HIcon(HIcons.Plus, size = 18.dp) },
                    onClick = { open = false; onAddWorkspace() },
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Box(Modifier.widthIn(max = 640.dp).appear(4)) { composer() }
        Spacer(Modifier.height(18.dp))
        if (customization.capsules != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.widthIn(max = 640.dp).appear(5),
            ) { customization.capsules.forEach { capsule -> Pill(capsule.label, icon = HIcons.Sparkle, onClick = { onCustomPrompt(capsule.prompt) }) } }
        } else {
            val ideas = listOf(
                Triple(HIcons.ListIcon, stringResource(R.string.chip_plan), "拆步骤、逐项执行"),
                Triple(HIcons.Target, stringResource(R.string.chip_goal), "长期跟踪，自动推进"),
                Triple(HIcons.Server, stringResource(R.string.chip_mcp), "接入外部工具"),
                Triple(HIcons.Cpu, stringResource(R.string.chip_provider), "自带 API Key"),
            )
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ideas.chunked(2).forEachIndexed { r, pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEachIndexed { k, (icon, title, sub) ->
                            val i = r * 2 + k
                            IdeaCard(icon, title.substringBefore(" /"), sub, Modifier.weight(1f).appear(5 + i)) { onChip(i) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

/** 按时段问候（apple.com 式一句大标题）。 */
internal fun heroGreeting(hour: Int): String = when (hour) {
    in 5..10 -> "早上好"
    in 11..13 -> "中午好"
    in 14..17 -> "下午好"
    in 18..22 -> "晚上好"
    else -> "夜深了"
}

/** 建议卡：彩色图标块 + 标题 + 一行说明；按压弹簧缩放。 */
@Composable
private fun IdeaCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, modifier: Modifier, onClick: () -> Unit) {
    val c = HoshinoTheme.colors
    app.hoshino.harness.ui.components.HCard(modifier, onClick = onClick, contentPadding = PaddingValues(14.dp)) {
        app.hoshino.harness.ui.components.IconTile(icon, app.hoshino.harness.ui.components.tileTint(title), size = 32.dp)
        Spacer(Modifier.height(10.dp))
        Text(title, style = HoshinoTheme.type.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, style = HoshinoTheme.type.footnote, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
