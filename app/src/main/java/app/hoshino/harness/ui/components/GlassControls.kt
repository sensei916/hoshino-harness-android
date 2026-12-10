package app.hoshino.harness.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/** Grouped rows borrow the surrounding glass surface; add a lens only while operated. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.glassClickableRow(onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val glass = HoshinoTheme.ambientGlass
    val focused by interaction.collectIsFocusedAsState()
    val c = HoshinoTheme.colors
    val shape = HoshinoShapes.small
    val chrome = if (glass) Modifier.liquidChoiceFeedback(shape, interaction)
        .then(if (focused) Modifier.border(1.dp, c.accent, shape) else Modifier)
    else Modifier.clip(shape)
    return this.then(chrome).combinedClickable(
        interactionSource = interaction,
        indication = LocalIndication.current,
        role = Role.Button,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** Original uses the stock Material popup; glass animates the pane within a native popup window. */
@Composable
fun HDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (HoshinoTheme.ambientGlass) {
        if (expanded) LiquidDropdownPopup(onDismissRequest, modifier, offset, scrollState, properties, content = content)
    } else DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        scrollState = scrollState,
        properties = properties,
        content = content,
    )
}

/** Preserve native item layout, enabled actions, check labels and ripple for existing call sites. */
@Composable
fun HDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null,
) {
    if (!HoshinoTheme.ambientGlass) {
        DropdownMenuItem(
            text = text, onClick = onClick, modifier = modifier, leadingIcon = leadingIcon,
            trailingIcon = trailingIcon, enabled = enabled, contentPadding = contentPadding,
            interactionSource = interactionSource,
        )
        return
    }
    val interactive = enabled && LocalGlassMenuInputReady.current
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = HoshinoShapes.small
    val c = HoshinoTheme.colors
    // A choice shares its popup glass. Like the upstream glass popup, an option does not
    // grow/reflow the menu; the light begins at the action inside its fixed hit area.
    val chrome = modifier.liquidChoiceFeedback(shape, interaction, interactive, stayStill = true)
        .then(if (interactive && focused) Modifier.border(1.dp, c.accent, shape) else Modifier)
    DropdownMenuItem(
        text = text, onClick = onClick, modifier = chrome, leadingIcon = leadingIcon,
        trailingIcon = trailingIcon, enabled = interactive, contentPadding = contentPadding,
        interactionSource = interaction,
    )
}
