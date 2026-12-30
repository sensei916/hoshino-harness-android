package app.hoshino.harness.ui.chat

import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.LocalGlassMenuInputReady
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.AgentPreset
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.Pill
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

@Composable
internal fun AttachMenuButton(onAddAttachment: (AttachmentKind) -> Unit) {
    val c = HoshinoTheme.colors
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.attach_add)
    GlassFlightDropdown(
        expanded = open,
        onDismissRequest = { open = false },
        surface = LiquidSurface.ComposerAttachmentMenu,
        anchor = {
            Box(
                Modifier.size(40.dp)
                    .chatGlass(CircleShape, c.accent.copy(alpha = 0.18f), emphasized = open, original = Modifier.clip(CircleShape))
                    .clickable(role = Role.Button) { open = true }
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                HIcon(HIcons.Plus, size = 20.dp, tint = c.text2)
            }
        },
    ) {
        listOf(
            Triple(AttachmentKind.File, stringResource(R.string.attach_file), HIcons.File),
            Triple(AttachmentKind.Image, stringResource(R.string.attach_image), HIcons.Image),
            Triple(AttachmentKind.Camera, stringResource(R.string.attach_camera), HIcons.Camera),
            Triple(AttachmentKind.WorkspaceFile, stringResource(R.string.attach_workspace), HIcons.At),
        ).forEach { (kind, label, icon) ->
            DropdownMenuItem(
                text = { GlassFlightStaticLabel(label, HoshinoTheme.type.body, c.text) },
                leadingIcon = { HIcon(icon, size = 18.dp) },
                enabled = LocalGlassMenuInputReady.current,
                onClick = { open = false; onAddAttachment(kind) },
            )
        }
    }
}

@Composable
internal fun ModeChip(
    presets: List<AgentPreset>,
    selectedId: String,
    planMode: Boolean,
    onPick: (String) -> Unit,
    onTogglePlan: (Boolean) -> Unit,
    onManage: () -> Unit,
) {
    val c = HoshinoTheme.colors
    var open by remember { mutableStateOf(false) }
    val name = presets.firstOrNull { it.id == selectedId }?.name ?: "Standard"
    Box {
        Pill(if (planMode) "$name · 规划" else name, icon = HIcons.Sparkle, trailing = HIcons.ChevronDown, onClick = { open = true })
        HDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            presets.forEach { p ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 260.dp)) {
                            Text(p.name, style = HoshinoTheme.type.body, color = c.text)
                            Text(p.description, style = HoshinoTheme.type.caption, color = c.text3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    trailingIcon = { if (p.id == selectedId) HIcon(HIcons.Check, size = 16.dp, tint = c.accent) },
                    onClick = { open = false; onPick(p.id) },
                )
            }
            Hairline()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.plan_mode), style = HoshinoTheme.type.body, color = c.text) },
                leadingIcon = { HIcon(HIcons.ListIcon, size = 18.dp) },
                trailingIcon = {
                    Box(
                        Modifier.size(18.dp).chatGlass(
                            HoshinoShapes.small, if (planMode) c.accent.copy(alpha = 0.42f) else c.surface, emphasized = planMode,
                            original = Modifier.clip(HoshinoShapes.small).background(if (planMode) c.accent else c.surface)
                                .border(1.5.dp, if (planMode) c.accent else c.text3, HoshinoShapes.small),
                        ),
                        contentAlignment = Alignment.Center,
                    ) { if (planMode) HIcon(HIcons.Check, size = 12.dp, tint = if (HoshinoTheme.ambientGlass) c.text else c.onAccent) }
                },
                onClick = { onTogglePlan(!planMode) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.manage_presets), style = HoshinoTheme.type.body, color = c.text) },
                leadingIcon = { HIcon(HIcons.Settings, size = 18.dp) },
                onClick = { open = false; onManage() },
            )
        }
    }
}

internal val ComposerShape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)

/** m2.25：输入框工具行里权限胶囊的短名。 */
internal fun tierShortLabel(t: PermissionTier): String = when (t) {
    PermissionTier.ReadOnly -> "只读"
    PermissionTier.WorkspaceWrite -> "工作区"
    PermissionTier.FullAccess -> "完全访问"
}
