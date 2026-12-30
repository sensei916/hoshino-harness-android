package app.hoshino.harness.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.pressScale
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

@Composable
fun HIcon(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = HoshinoTheme.colors.text2, size: Dp = 20.dp) {
    Icon(icon, contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** 44dp 触控目标的图标按钮；按下有弹簧缩放。 */
@Composable
fun IconBtn(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = HoshinoTheme.colors.text,
    enabled: Boolean = true,
    iconSize: Dp = 20.dp,
) {
    val c = HoshinoTheme.colors
    val glass = HoshinoTheme.ambientGlass
    val interaction = remember { MutableInteractionSource() }
    val focused = if (glass && enabled) interaction.collectIsFocusedAsState().value else false
    Box(
        modifier
            .size(if (glass) 48.dp else 44.dp)
            .then(if (glass) Modifier else Modifier.pressScale(interaction, 0.88f))
            .clip(CircleShape)
            .clickable(interaction, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (glass) {
            // Inset visual lens, larger native clickable bounds; adjacent controls don't fuse.
            Box(Modifier.size(38.dp).liquidControlSurface(CircleShape, interaction, if (enabled) c.fill else c.surface, enabled = enabled, pull = true)
                .then(if (focused) Modifier.border(1.5.dp, c.accent, CircleShape) else Modifier))

        }
        Icon(icon, contentDescription, Modifier.size(iconSize), tint = if (enabled) tint else tint.copy(alpha = 0.35f))
    }
}

/** m2.25：DangerSoft = 浅红底 + 红字（「停止」这类次要但危险的操作，不抢主操作的视觉）。 */
enum class BtnStyle { Primary, Accent, Secondary, Ghost, Danger, DangerSoft }

/** 胶囊按钮（apple.com 的「了解更多 / 购买」）：实色强调、浅填充次按钮、无描边；按压弹簧缩放。 */
@Composable
fun HButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BtnStyle = BtnStyle.Secondary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = HoshinoTheme.colors
    val (bg, fg) = when (style) {
        BtnStyle.Primary -> c.primary to c.onPrimary
        BtnStyle.Accent -> c.accent to c.onAccent
        BtnStyle.Secondary -> c.fill to c.text
        BtnStyle.Ghost -> Color.Transparent to c.accent
        BtnStyle.Danger -> c.danger to c.onAccent
        BtnStyle.DangerSoft -> c.dangerSoft to c.danger
    }
    val glass = HoshinoTheme.ambientGlass
    val solid = style == BtnStyle.Primary || style == BtnStyle.Accent || style == BtnStyle.Danger
    val solidBase = if (glass && style == BtnStyle.Danger) glassDangerBase(bg, c.isDark) else bg
    val tint = when {
        !glass -> if (enabled) fg else fg.copy(alpha = 0.5f)
        !enabled -> c.text2.copy(alpha = 0.72f)
        solid -> glassOnSolid(solidBase)
        style == BtnStyle.DangerSoft -> glassDangerBase(fg, c.isDark)
        else -> fg
    }
    val interaction = remember { MutableInteractionSource() }
    val focused = if (glass && enabled) interaction.collectIsFocusedAsState().value else false
    Row(
        modifier
            .heightIn(min = if (glass || !compact) 48.dp else 36.dp)
            .then(if (glass) Modifier else Modifier.pressScale(interaction))
            .then(if (glass) {
                val layer = when {
                    !enabled -> c.fill
                    solid -> solidBase
                    style == BtnStyle.DangerSoft -> c.dangerSoft
                    else -> c.surface
                }
                // Solid accents keep a stable, contrast-safe base through the reflective overlay.
                (if (enabled && solid) Modifier.background(solidBase, HoshinoShapes.pill) else Modifier)
                    .liquidControlSurface(HoshinoShapes.pill, interaction, layer, emphasized = enabled && solid, enabled = enabled, pull = true)
            } else Modifier.clip(HoshinoShapes.pill).background(if (enabled) bg else bg.copy(alpha = bg.alpha * 0.4f)))
            .then(if (focused) Modifier.border(1.5.dp, if (solid) tint else c.accent, HoshinoShapes.pill) else Modifier)
            .clickable(interaction, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact) 16.dp else 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(if (compact) 15.dp else 17.dp), tint = tint)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = if (compact) HoshinoTheme.type.caption.copy(fontWeight = FontWeight.SemiBold) else HoshinoTheme.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            maxLines = 1,
        )
    }
}

/** Choose the legible pole of the actual tint, including user accent overrides. */
internal fun glassOnSolid(tint: Color): Color = if (tint.luminance() > 0.179f) Color.Black else Color.White

/** Danger red sits near the legibility crossover. Give its glossy bevel more contrast headroom. */
internal fun glassDangerBase(tint: Color, dark: Boolean): Color =
    lerp(tint, if (dark) Color.White else Color.Black, 0.19f)

/** 胶囊（快捷入口、筛选、选择器）：浅填充底，选中为淡强调底；无描边。 */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    icon: ImageVector? = null,
    trailing: ImageVector? = null,
    color: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = HoshinoTheme.colors
    val fg = color ?: if (selected) c.accent else c.text2
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.accentSoft else c.fill, HoshinoMotion.tween(HoshinoTheme.motion), label = "pill")
    val glass = HoshinoTheme.ambientGlass
    val focused = if (glass && onClick != null) interaction.collectIsFocusedAsState().value else false
    Row(
        modifier
            .heightIn(min = if (glass && onClick != null) 48.dp else 34.dp)
            .then(if (!glass && onClick != null) Modifier.pressScale(interaction) else Modifier)
            .then(when {
                glass && onClick != null -> Modifier.liquidControlSurface(HoshinoShapes.pill, interaction, bg, emphasized = selected)
                glass -> Modifier.glassSurface(HoshinoShapes.pill, bg, emphasized = selected)
                else -> Modifier.clip(HoshinoShapes.pill).background(bg)
            })
            .then(if (focused) Modifier.border(1.5.dp, c.accent, HoshinoShapes.pill) else Modifier)
            .then(if (onClick != null) Modifier.clickable(interaction, LocalIndication.current, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(15.dp), tint = fg)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = HoshinoTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = if (selected) c.accent else color ?: c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) {
            Spacer(Modifier.width(4.dp))
            Icon(trailing, null, Modifier.size(14.dp), tint = c.text3)
        }
    }
}

/** 小标签（来源、状态）：胶囊形、浅底。 */
@Composable
fun Tag(text: String, color: Color = HoshinoTheme.colors.text2, bg: Color = HoshinoTheme.colors.fill, modifier: Modifier = Modifier) {
    Text(
        text,
        (if (HoshinoTheme.ambientGlass) modifier.glassSurface(HoshinoShapes.pill, bg)
        else modifier.clip(HoshinoShapes.pill).background(bg)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = HoshinoTheme.type.footnote.copy(fontWeight = FontWeight.Medium),
        color = color,
        maxLines = 1,
    )
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 7.dp) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}
