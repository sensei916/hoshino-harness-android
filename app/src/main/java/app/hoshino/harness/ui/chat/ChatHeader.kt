package app.hoshino.harness.ui.chat

import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.components.markdownText
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch
import app.hoshino.harness.ui.diy.DiySlot
import androidx.compose.runtime.State
import app.hoshino.harness.core.SessionState

@Composable
internal fun ChatPanels.ChatHeader(
    vm: ChatViewModel,
    currentId: String?,
    current: SessionInfo?,
    composer: ComposerState,
    connection: ConnectionState,
    editingDraft: ConversationDrafts.Field,
    sessionState: State<SessionState>,
    presetName: String,
    tier: PermissionTier,
    navigate: (String) -> Unit,
    openDrawer: () -> Unit,
) {
    val c = HoshinoTheme.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by editingDraft
    DiySlot("topbar",onNavigate={navigate(it)},onPrompt={input=TextFieldValue(it)}) { Row(
        Modifier.fillMaxWidth().height(56.dp)
            .then(if (HoshinoTheme.ambientGlass) Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                .chatGlass(HoshinoShapes.card, c.surface) else Modifier)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(HIcons.Menu, stringResource(R.string.cd_sidebar), openDrawer)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(current?.title ?: stringResource(R.string.new_session), style = HoshinoTheme.type.bodyMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ConnectionDot(connection == ConnectionState.Connected, connection == ConnectionState.Connecting)
                Spacer(Modifier.width(5.dp))
                Text(
                    "${connection.label} · $presetName${if (composer.planMode) stringResource(R.string.plan_suffix) else ""} · ",
                    style = HoshinoTheme.type.caption, color = c.text3, maxLines = 1,
                )
                Text(
                    tier.label,
                    style = HoshinoTheme.type.caption,
                    color = if (tier == PermissionTier.FullAccess) c.danger else c.text3,
                    maxLines = 1,
                )
            }
        }
        DualCoreBadge(currentId, current?.title ?: "新会话", connection == ConnectionState.Connected,
            current?.running == true, { vm.openSession(it) }, { vm.toast(it) })
        Box {
            var views by remember { mutableStateOf(false) }
            IconBtn(HIcons.Phone, stringResource(R.string.screen_views), { views = true })
            HDropdownMenu(expanded = views, onDismissRequest = { views = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.android_view)) }, onClick = {
                    views = false
                    navigate(Routes.VIRTUAL_SCREEN)
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.mcp_view)) }, onClick = {
                    views = false
                    navigate(Routes.MCP_VIEW)
                })
            }
        }
        IconBtn(HIcons.Edit2, stringResource(R.string.new_session), { vm.newSession(); input = TextFieldValue("") })
        Box {
            var menu by remember { mutableStateOf(false) }
            IconBtn(HIcons.More, stringResource(R.string.cd_more), { menu = true })
            HDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val s = current
                val entries = listOf(
                    MenuEntry("复制整个会话为 Markdown",HIcons.Copy) {app.hoshino.harness.ui.components.copyToClipboard(ctx,sessionState.value.items.joinToString("\n\n"){it.markdownText()})},
                    MenuEntry("截当前屏幕",HIcons.Image) {scope.launch {runCatching{app.hoshino.harness.core.AppSurface.capture()}.onSuccess{app.hoshino.harness.ui.tools.CaptureRequests.selection.value=app.hoshino.harness.ui.tools.CaptureSelection(screen=it);navigate(Routes.SCREENSHOT)}.onFailure{vm.toast(it.message ?: "截图失败")}}},
                    MenuEntry(stringResource(R.string.pdf_menu),HIcons.Image) {app.hoshino.harness.ui.tools.CaptureRequests.selection.value=app.hoshino.harness.ui.tools.CaptureSelection(items=sessionState.value.items.toList(),title=s?.title.orEmpty());navigate(Routes.SCREENSHOT)},
                    MenuEntry(stringResource(R.string.menu_rename), HIcons.Edit) { s?.let { renameTarget = it } },
                    MenuEntry(stringResource(R.string.menu_fork), HIcons.Fork) { s?.let { vm.fork(it.id) } },
                    MenuEntry(stringResource(R.string.menu_export), HIcons.Download) { s?.let { vm.export(it.id) } },
                    MenuEntry("分享回放网页（离线 HTML）", HIcons.Download) { s?.let { vm.export(it.id, app.hoshino.harness.core.SessionExportFormat.Replay) } },
                    MenuEntry(stringResource(R.string.menu_trajectory), HIcons.Layers) { navigate(Routes.TRAJECTORY) },
                    MenuEntry(stringResource(R.string.menu_context), HIcons.Gauge) { showContext = true },
                    MenuEntry(stringResource(R.string.menu_stats), HIcons.Chart) { showStats = true },
                    MenuEntry(stringResource(R.string.menu_archive), HIcons.Archive) { s?.let { vm.setArchived(it.id, true) } },
                    MenuEntry(stringResource(R.string.menu_delete), HIcons.Trash, danger = true) { s?.let { deleteTargets = listOf(it) } },
                )
                entries.forEachIndexed { i, e ->
                    if (i == 6) Hairline()
                    val enabled = s != null || i == 4
                    DropdownMenuItem(
                        text = { Text(e.label, style = HoshinoTheme.type.body, color = if (!enabled) c.text3 else if (e.danger) c.danger else c.text) },
                        leadingIcon = { HIcon(e.icon, size = 18.dp, tint = if (e.danger) c.danger else c.text2) },
                        enabled = enabled,
                        onClick = { menu = false; e.onClick() },
                    )
                }
            }
        }
    }
    Hairline()

    }
}
