package app.hoshino.harness.ui.drawer

import app.hoshino.harness.ui.theme.appear
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.ui.chat.Spinner
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.components.longPressClickable
import app.hoshino.harness.ui.components.relativeTime
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.chat.chatGlass

@Composable
internal fun NavEntry(icon: ImageVector?, label: String, indent: Boolean = false, trailing: ImageVector? = null, onClick: () -> Unit) {
    val c = HoshinoTheme.colors
    Row(
        Modifier.padding(horizontal = 8.dp).then(if (HoshinoTheme.ambientGlass) Modifier.padding(vertical = 2.dp) else Modifier)
            .fillMaxWidth().heightIn(min = 44.dp)
            .chatGlass(HoshinoShapes.small, original = Modifier.clip(HoshinoShapes.small)).clickable(onClick = onClick)
            .padding(start = if (indent) 50.dp else 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            app.hoshino.harness.ui.components.IconTile(icon, app.hoshino.harness.ui.components.tileTint(label), size = 28.dp)
            Spacer(Modifier.width(12.dp))
        }
        Text(label, style = HoshinoTheme.type.body, color = if (indent) c.text2 else c.text, modifier = Modifier.weight(1f))
        if (trailing != null) HIcon(trailing, size = 14.dp, tint = c.text3)
    }
}

/** 会话行：点按打开（多选时勾选），长按弹出操作（多选时勾选），向左滑出删除（确认后才删）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionRow(
    s: SessionInfo,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selecting: Boolean = false,
    checked: Boolean = false,
    onSwipeDelete: (() -> Unit)? = null,
    /** m2.22：首次出现时按序号错峰淡入（每行 +45ms，最多 8 行），只动 graphicsLayer。 */
    stagger: Int = 0,
) = Box(Modifier.appear(stagger.coerceAtLeast(0), distance = 8.dp, key = "row-${s.id}")) { SessionRowInner(s, selected, onClick, onLongClick, selecting, checked, onSwipeDelete) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionRowInner(
    s: SessionInfo,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selecting: Boolean,
    checked: Boolean,
    onSwipeDelete: (() -> Unit)?,
) {
    val c = HoshinoTheme.colors
    if (onSwipeDelete == null || selecting) { SessionRowContent(s, selected, onClick, onLongClick, selecting, checked); return }
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
        if (value == SwipeToDismissBoxValue.EndToStart) onSwipeDelete()
        false // 不在滑动时直接删：交给确认对话框，行复位。
    })
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            // 只在真正左滑时画红色删除底：静止时也画（哪怕 35% 透明）会从当前会话的半透明强调底、圆角缝里透出红色。
            if (state.dismissDirection == SwipeToDismissBoxValue.EndToStart) Row(Modifier.fillMaxSize().padding(horizontal = 8.dp).chatGlass(
                    HoshinoShapes.small, c.danger.copy(alpha = 0.52f), emphasized = true,
                    original = Modifier.clip(HoshinoShapes.small).background(c.danger.copy(alpha = (0.35f + state.progress * 0.65f).coerceIn(0f, 1f))),
                ).padding(end = 18.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val dangerInk = if (HoshinoTheme.ambientGlass) c.danger else c.onAccent
                HIcon(HIcons.Trash, size = 18.dp, tint = dangerInk)
                Spacer(Modifier.width(6.dp))
                Text("删除", style = HoshinoTheme.type.caption, color = dangerInk)
            }
        },
    ) { SessionRowContent(s, selected, onClick, onLongClick, selecting, checked) }
}

@Composable
private fun SessionRowContent(s: SessionInfo, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, selecting: Boolean, checked: Boolean) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    // m2.21：当前会话淡强调底 + 强调色标题（颜色过渡），其余透明。
    val rowBg by androidx.compose.animation.animateColorAsState(if (selected || checked) c.accentSoft else c.bg, app.hoshino.harness.ui.theme.HoshinoMotion.tween(HoshinoTheme.motion), label = "session-row")
    Row(
        Modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            .then(if (HoshinoTheme.ambientGlass) Modifier.padding(vertical = 2.dp) else Modifier)
            .chatGlass(
                HoshinoShapes.small, if (selected || checked) c.accent.copy(alpha = 0.37f) else c.surface,
                emphasized = selected || checked,
                original = Modifier.clip(HoshinoShapes.small).background(rowBg),
            )
            .longPressClickable(onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = 44.dp)
            .padding(start = if (selecting) 8.dp else 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Box(
                Modifier.size(20.dp).chatGlass(
                    HoshinoShapes.small, if (checked) c.accent.copy(alpha = 0.48f) else c.surface, emphasized = checked,
                    original = Modifier.clip(HoshinoShapes.small).background(if (checked) c.accent else c.surface)
                        .border(1.5.dp, if (checked) c.accent else c.text3, HoshinoShapes.small),
                ), contentAlignment = Alignment.Center,
            ) {
                if (checked) HIcon(HIcons.Check, size = 13.dp, tint = if (HoshinoTheme.ambientGlass) c.text else c.onAccent)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (s.pinned && !selecting) { HIcon(HIcons.Flag, size = 12.dp, tint = c.text3); Spacer(Modifier.width(4.dp)) }
        Text(s.title, style = if (selected) t.body.copy(fontWeight = FontWeight.SemiBold) else t.body, color = if (selected) c.accent else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        if (s.running) {
            Spinner(10.dp)
        } else {
            Text(relativeTime(s.updatedAt), style = t.codeSmall, color = c.text3)
        }
    }
}

@Composable
fun RunningDot() {
    val c = HoshinoTheme.colors
    Box(Modifier.size(6.dp).clip(CircleShape).background(c.accent))
}
