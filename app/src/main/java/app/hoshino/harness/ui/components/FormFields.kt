package app.hoshino.harness.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.hoshino.harness.ui.theme.HoshinoMotion
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

/** 输入框：surface + 发丝线 + 12 圆角 */
@Composable
fun HTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    mono: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    password: Boolean = false,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    leading: ImageVector? = null,
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val glass = HoshinoTheme.ambientGlass
    // Upstream GlassInput is a pill at its single-line height; the original
    // and multiline editor keep their existing corner and caret geometry.
    val fieldShape = if (glass && singleLine) HoshinoShapes.pill else HoshinoShapes.small
    var reveal by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        if (label != null) {
            Text(label, style = t.caption.copy(fontWeight = FontWeight.Medium), color = c.text2)
            Spacer(Modifier.height(8.dp))
        }
        val focus = remember { MutableInteractionSource() }
        val focused by focus.collectIsFocusedAsState()
        val ring by animateColorAsState(if (focused) c.accent.copy(alpha = 0.7f) else Color.Transparent, HoshinoMotion.tween(HoshinoTheme.motion), label = "field-ring")
        val placeholderText: @Composable () -> Unit = {
            Text(placeholder, style = if (mono) t.code else t.body, color = if (glass) c.text2 else c.text3,
                maxLines = if (singleLine) 1 else 4, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(if (glass) Modifier.liquidControlSurface(fieldShape, focus, c.fill, emphasized = focused, field = true)
                    else Modifier.clip(HoshinoShapes.small).background(c.fill))
                .border(1.5.dp, ring, fieldShape)
                .padding(horizontal = 14.dp, vertical = if (glass) 0.dp else 12.dp),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        ) {
            if (leading != null) {
                HIcon(leading, modifier = if (glass && !singleLine) Modifier.padding(top = 12.dp) else Modifier,
                    size = 18.dp, tint = c.text3)
                Spacer(Modifier.width(8.dp))
            }
            Box(Modifier.weight(1f)) {
                if (!glass && value.isEmpty()) placeholderText()
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else minLines,
                    textStyle = (if (mono) t.code else t.body).copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    visualTransformation = if (password && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
                    interactionSource = focus,
                    modifier = Modifier.fillMaxWidth().then(
                        if (glass && label != null) Modifier.semantics { contentDescription = label } else Modifier,
                    ),
                    decorationBox = { innerTextField ->
                        if (glass) {
                            // Keep the whole field pad inside BasicTextField's native focus and gesture target.
                            Box(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 12.dp),
                                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                            ) {
                                if (value.isEmpty()) placeholderText()
                                innerTextField()
                            }
                        } else innerTextField()
                    },
                )
            }
            if (password) {
                Spacer(Modifier.width(8.dp))
                if (glass) IconBtn(
                    if (reveal) HIcons.EyeOff else HIcons.Eye,
                    if (reveal) "隐藏密码" else "显示密码",
                    onClick = { reveal = !reveal },
                    tint = c.text2,
                    iconSize = 18.dp,
                ) else Box(Modifier.size(24.dp).clip(CircleShape).clickable { reveal = !reveal }, contentAlignment = Alignment.Center) {
                    HIcon(if (reveal) HIcons.EyeOff else HIcons.Eye, size = 18.dp, tint = c.text3)
                }
            }
        }
        if (hint != null) {
            Spacer(Modifier.height(6.dp))
            Text(hint, style = t.caption, color = c.text3)
        }
    }
}

// ---------------------------------------------------------------- 列表 / 页面

/** 分组小标题（Mika GroupLabel / apple.com 眉题）：与卡片内文字左对齐。 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: @Composable (RowScope.() -> Unit)? = null) {
    val c = HoshinoTheme.colors
    Row(
        modifier.fillMaxWidth().padding(start = 32.dp, end = 20.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = HoshinoTheme.type.eyebrow, color = c.text2, modifier = Modifier.weight(1f))
        trailing?.invoke(this)
    }
}

/**
 * 列表图标块配色：m2.22 起收敛为单一强调色（不再按标题取彩虹色，避免花哨）。保留函数签名，插件/DIY 调用不受影响。
 */
fun tileTint(@Suppress("UNUSED_PARAMETER") key: String): Color = Color.Unspecified // IconTile 解析为当前主题强调色

/** 列表行左侧的图标块（30dp，圆角 9）：中性浅灰底 + 图标色（强调色 / 灰 / 危险红），不再用彩色淡底。 */
@Composable
fun IconTile(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 30.dp) {
    val c = HoshinoTheme.colors
    val surface = if (HoshinoTheme.ambientGlass) Modifier.glassSurface(HoshinoShapes.tile, c.fill)
        else Modifier.clip(HoshinoShapes.tile).background(c.fill)
    Box(modifier.size(size).then(surface), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.6f), tint = if (tint == Color.Unspecified) c.accent else tint)
    }
}

@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    titleColor: Color = HoshinoTheme.colors.text,
    value: String? = null,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val interactive = onClick != null || onLongClick != null
    val rowActions = if (!interactive) Modifier else if (HoshinoTheme.ambientGlass) {
        Modifier.glassClickableRow(onClick = onClick ?: {}, onLongClick = onLongClick)
    } else Modifier.longPressClickable(onClick = onClick ?: {}, onLongClick = onLongClick)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .then(rowActions)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            IconTile(icon, if (titleColor == c.text) tileTint(title) else titleColor)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = t.body, color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = t.caption, color = c.text2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(value, style = t.body, color = c.text2, maxLines = 1, modifier = Modifier.widthIn(max = 160.dp), overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing(this)
        }
        if (showChevron) {
            Spacer(Modifier.width(6.dp))
            HIcon(HIcons.ChevronRight, size = 16.dp, tint = c.text3)
        }
    }
}

/** 列表分组（Mika 简约列表 / iOS inset grouped）：白底圆角卡，浅色下极淡阴影、深色下细描边。 */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = HoshinoTheme.colors
    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardSurface(c, elevated = false),
    ) { androidx.compose.runtime.CompositionLocalProvider(LocalHairlineInset provides 16.dp) { content() } }
}
