package app.hoshino.harness.ui.components

import app.hoshino.harness.appearance.LiquidSurface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.appear
import app.hoshino.harness.ui.theme.pressScale
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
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
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import app.hoshino.harness.ui.theme.relayGlassWindowLight
import java.util.Locale
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- 品牌

/** m2.22 标志路径（48 坐标系，与 brand/gen_icon_m2_22.py 生成的启动图标同一组）：两根圆角竖杆 + 四分块星。 */
private val MARK_PATHS = listOf(
    "M10.90,7.0 L13.10,7.0 Q15.50,7.0 15.50,9.40 L15.50,38.60 Q15.50,41.0 13.10,41.0 L10.90,41.0 Q8.50,41.0 8.50,38.60 L8.50,9.40 Q8.50,7.0 10.90,7.0 Z",
    "M34.90,7.0 L37.10,7.0 Q39.50,7.0 39.50,9.40 L39.50,38.60 Q39.50,41.0 37.10,41.0 L34.90,41.0 Q32.50,41.0 32.50,38.60 L32.50,9.40 Q32.50,7.0 34.90,7.0 Z",
    "M24.55,23.45 L24.55,10.95 Q27.55,20.45 30.95,23.45 Z",
    "M24.55,24.55 L24.55,37.05 Q27.55,27.55 30.95,24.55 Z",
    "M23.45,24.55 L23.45,37.05 Q20.45,27.55 17.05,24.55 Z",
    "M23.45,23.45 L23.45,10.95 Q20.45,20.45 17.05,23.45 Z",
)
private val MarkGradient = listOf(Color(0xFF6CC6FF), Color(0xFF0A6CF0))

/**
 * H 字母标（m2.22）：圆角竖杆 + 四分块星，块间留缝，统一浅天蓝→系统蓝渐变（与启动图标一致）。
 * 传入 [barColor]/[starColor] 时改用纯色（单色场景，如水印）。
 */
@Composable
fun HoshinoMark(
    size: Dp,
    modifier: Modifier = Modifier,
    barColor: Color? = null,
    starColor: Color? = null,
) {
    val parts = remember { MARK_PATHS.map { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier.size(size)) {
        val s = this.size.width / 48f
        scale(s, s, pivot = Offset.Zero) {
            val brush = androidx.compose.ui.graphics.Brush.linearGradient(MarkGradient, start = Offset(8f, 7f), end = Offset(40f, 41f))
            parts.forEachIndexed { i, path ->
                val solid = if (i < 2) barColor else starColor
                if (solid != null) drawPath(path, solid) else drawPath(path, brush)
            }
        }
    }
}

/** 标志 + 字标，间距 = 标志高 × 0.4 */
@Composable
fun HoshinoWordmark(markSize: Dp = 28.dp, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        HoshinoMark(markSize)
        Spacer(Modifier.width(markSize * 0.4f))
        Text(
            "Hoshino Harness",
            style = HoshinoTheme.type.title.copy(fontWeight = FontWeight.SemiBold, letterSpacing = HoshinoTheme.type.headline.letterSpacing),
            color = c.text,
        )
    }
}

// ---------------------------------------------------------------- 基础件

/** 分组卡片里的分隔线从文字处开始（Mika / iOS inset 分隔线）；卡片外为通栏。 */
val LocalHairlineInset = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = HoshinoTheme.colors.line) {
    val px = with(LocalDensity.current) { 1f.toDp() }
    Box(modifier.padding(start = LocalHairlineInset.current).fillMaxWidth().height(px).background(color))
}

@Composable
fun VHairline(modifier: Modifier = Modifier, color: Color = HoshinoTheme.colors.line) {
    val px = with(LocalDensity.current) { 1f.toDp() }
    Box(modifier.fillMaxHeight().width(px).background(color))
}

/** 卡片：surface + 1px 发丝线 + 圆角（m2.21：18 圆角，细线更淡）。 */
@Composable
fun Modifier.hairlineCard(
    bg: Color,
    line: Color,
    shape: androidx.compose.ui.graphics.Shape = HoshinoShapes.card,
): Modifier {
    if (!HoshinoTheme.ambientGlass) return clip(shape).background(bg).border(Dp.Hairline, line, shape)
    val c = HoshinoTheme.colors
    // Keep caller-supplied warning, danger and selection outlines instead of replacing them with neutral chrome.
    val glass = glassSurface(shape, bg, emphasized = line == c.accent)
    return if (line == c.line || line == c.edge) glass else glass.border(1.dp, line, shape)
}

/**
 * 卡片底（Mika cardSurface）：浅色下白底 + 极淡双层阴影 + 细描边；深色下只有描边。
 * 阴影只画一次（graphicsLayer 的 shadow），不随滚动重组。
 */
@Composable
fun Modifier.cardSurface(c: app.hoshino.harness.ui.theme.HoshinoColors, shape: androidx.compose.ui.graphics.Shape = HoshinoShapes.card, elevated: Boolean = true): Modifier {
    if (HoshinoTheme.ambientGlass) return glassSurface(shape, c.surface, emphasized = elevated)
    return (if (elevated && c.shadow.alpha > 0f) this.shadow(6.dp, shape, clip = false, ambientColor = c.shadow.copy(alpha = 0.06f), spotColor = c.shadow.copy(alpha = 0.06f)) else this)
        .clip(shape).background(c.surface).border(Dp.Hairline, c.edge, shape)
}

@Composable
fun HCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HoshinoTheme.colors
    val glass = HoshinoTheme.ambientGlass
    val interaction = remember { MutableInteractionSource() }
    val focused = if (glass && onClick != null) interaction.collectIsFocusedAsState().value else false
    Column(
        modifier
            .fillMaxWidth()
            .then(when {
                glass && onClick != null -> Modifier.liquidControlSurface(HoshinoShapes.card, interaction, c.surface, field = true)
                onClick != null -> Modifier.pressScale(interaction).cardSurface(c)
                else -> Modifier.cardSurface(c)
            })
            .then(if (focused) Modifier.border(1.5.dp, c.accent, HoshinoShapes.card) else Modifier)
            .then(if (onClick != null) Modifier.clickable(interaction, LocalIndication.current, onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content,
    )
}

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
private fun glassOnSolid(tint: Color): Color = if (tint.luminance() > 0.179f) Color.Black else Color.White

/** Danger red sits near the legibility crossover. Give its glossy bevel more contrast headroom. */
private fun glassDangerBase(tint: Color, dark: Boolean): Color =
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

/** iOS 式开关：强调色轨道、白色圆钮、关时浅灰轨道无描边。 */
@Composable
fun HSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) =
    renderSwitch(checked, onCheckedChange, enabled, settingsThumb = false)

@Composable
internal fun HSettingsSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) =
    renderSwitch(checked, onCheckedChange, enabled, settingsThumb = true, modifier = modifier)

@Composable
private fun renderSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean, settingsThumb: Boolean, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    if (settingsThumb && HoshinoTheme.allowsLiquid(LiquidSurface.SettingsThumb)) {
        LiquidSwitch(checked, onCheckedChange, enabled, modifier)
        return
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = c.accent,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = if (c.isDark) Color(0x52787880) else Color(0x29787880),
            uncheckedBorderColor = Color.Transparent,
            disabledCheckedTrackColor = c.accent.copy(alpha = 0.4f),
            disabledUncheckedTrackColor = c.fill,
            disabledUncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun HCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit, danger: Boolean = false) {
    val c = HoshinoTheme.colors
    val tint = if (danger) c.danger else c.accent
    if (HoshinoTheme.ambientGlass) {
        val lensTint = if (danger) glassDangerBase(tint, c.isDark) else tint
        // Decorative inset only: Material owns the entire checkbox hit target, role and toggle state.
        Box(contentAlignment = Alignment.Center) {
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)
            Box(Modifier.size(22.dp)
                .then(if (checked) Modifier.background(lensTint, shape) else Modifier)
                .glassSurface(shape, if (checked) lensTint else c.surface, emphasized = checked))
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = CheckboxDefaults.colors(
                    checkedColor = Color.Transparent,
                    uncheckedColor = c.text2,
                    checkmarkColor = glassOnSolid(lensTint),
                ),
            )
        }
    } else Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = CheckboxDefaults.colors(
            checkedColor = tint,
            uncheckedColor = c.text3,
            checkmarkColor = c.onAccent,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HSlider(value: Float, onValueChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int = 0) =
    renderSlider(value, onValueChange, range, steps, settingsThumb = false)

@Composable
internal fun HSettingsSlider(value: Float, onValueChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int = 0) =
    renderSlider(value, onValueChange, range, steps, settingsThumb = true)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun renderSlider(value: Float, onValueChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int, settingsThumb: Boolean) {
    val c = HoshinoTheme.colors
    val colors = SliderDefaults.colors(
        thumbColor = c.text,
        activeTrackColor = c.accent,
        inactiveTrackColor = c.surface2,
        activeTickColor = c.onAccent,
        inactiveTickColor = c.text3,
    )
    if (settingsThumb && HoshinoTheme.allowsLiquid(LiquidSurface.SettingsThumb)) LiquidRangeSlider(value, onValueChange, range, steps)
    else Slider(value = value, onValueChange = onValueChange, valueRange = range, steps = steps, colors = colors)
}

/** 细进度条 */
@Composable
fun ThinProgress(progress: Float, modifier: Modifier = Modifier, color: Color = HoshinoTheme.colors.accent) {
    val c = HoshinoTheme.colors
    Box(modifier.fillMaxWidth().height(3.dp).clip(HoshinoShapes.pill).background(c.surface2)) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().clip(HoshinoShapes.pill).background(color))
    }
}

/** 环形用量 */
@Composable
fun UsageRing(fraction: Float, modifier: Modifier = Modifier, size: Dp = 20.dp, stroke: Dp = 2.5.dp) {
    val c = HoshinoTheme.colors
    val color = when {
        fraction > 0.85f -> c.danger
        fraction > 0.65f -> c.warning
        else -> c.accent
    }
    Canvas(modifier.size(size)) {
        val w = stroke.toPx()
        val inset = w / 2
        translate(inset, inset) {
            val arcSize = Size(this.size.width - w, this.size.height - w)
            drawArc(c.line, 0f, 360f, false, size = arcSize, style = Stroke(w))
            drawArc(color, -90f, 360f * fraction.coerceIn(0f, 1f), false, size = arcSize, style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

/** 分段选择（iOS Segmented Control）：浅填充槽 + 白色滑块，选中项变化时滑块弹簧滑过去。 */
@Composable
fun <T> Segmented(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    liquidSelection: Boolean = false,
    glassTrackTone: Color? = null,
) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    val index = options.indexOf(selected).coerceAtLeast(0)
    val glass = liquidSelection && HoshinoTheme.allowsLiquid(LiquidSurface.ThemeSelection)
    BoxWithConstraints(
        (if (glass) modifier.selectableGroup().clip(HoshinoShapes.pill).background(glassTrackTone ?: c.fill)
        else modifier.clip(RoundedSmall).background(c.fill)).padding(3.dp),
    ) {
        val n = options.size.coerceAtLeast(1)
        val w = maxWidth / n
        val tabSources = if (glass) remember(n) { List(n) { MutableInteractionSource() } } else emptyList()
        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val touch = if (glass) rememberLiquidTabTouch(tabSources, index, w.value, enabled) else null
        val travel = if (glass) rememberLiquidTabFlight((w * index).value, w.value, enabled = enabled, followState = touch?.follow) else null
        if (options.isNotEmpty()) {
            if (glass) {
                Box(Modifier.matchParentSize().selectiveTabRim(n, index, isLtr, enabled, glassTrackTone) { travel?.value })
            } else {
                val x by animateDpAsState(w * index, HoshinoMotion.spring(motion, stiffness = Spring.StiffnessMedium), label = "seg")
                Box(
                    Modifier.matchParentSize().wrapContentWidth(Alignment.Start).offset(x = x).width(w)
                        .shadow(if (c.isDark) 0.dp else 1.5.dp, RoundedThumb, clip = false, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                        .clip(RoundedThumb).background(if (c.isDark) c.surface2 else c.surface),
                )
            }
        }
        Row(touch?.modifier ?: Modifier) {
            options.forEachIndexed { i, o ->
                val sel = o == selected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = if (glass) 48.dp else 34.dp)
                        .clip(if (glass) HoshinoShapes.pill else RoundedThumb)
                        .then(if (glass) Modifier.selectable(
                            selected = sel, enabled = enabled, role = Role.Tab,
                            interactionSource = tabSources[i], indication = LocalIndication.current,
                        ) { onSelect(o) }
                              else Modifier.clickable(enabled = enabled, role = Role.Tab) { onSelect(o) })
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(o),
                        style = HoshinoTheme.type.caption.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (!enabled) c.text3 else if (sel) c.text else c.text2,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// 滑块用 matchParentSize：在 Row 测量完后跟随整行高度。之前用 fillMaxHeight 会在 BottomSheet 等
// 不限高的父布局里撑满整屏（m2.21 回归：模型选择面板推理等级占满全屏、标题顶进状态栏）。

private val RoundedSmall = androidx.compose.foundation.shape.RoundedCornerShape(11.dp)
private val RoundedThumb = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)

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

/**
 * 二级页面骨架（apple.com / iOS 大标题）：顶栏只有返回和操作；页面顶部是大标题，向上滚动时大标题滑走、
 * 顶栏中间淡入小标题并出现细分隔线。内容首次进入时淡入上移。滚动进度只在 graphicsLayer 里读，不引起重组。
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrollable: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HoshinoTheme.colors
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val collapsePx = with(density) { 44.dp.toPx() }
    // 不可滚动的页面没有大标题，顶栏直接显示小标题。
    val progress: () -> Float = if (scrollable) { { (scroll.value / collapsePx).coerceIn(0f, 1f) } } else { { 1f } }
    Column(modifier.fillMaxSize().hoshinoBackdrop().statusBarsPadding()) {
        Box(
            Modifier.fillMaxWidth().height(52.dp).then(
                if (HoshinoTheme.ambientGlass) Modifier.glassSurface(HoshinoShapes.sheet, c.surface)
                else Modifier,
            ),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(HIcons.Back, "返回", onBack)
                Spacer(Modifier.weight(1f))
                actions(this)
            }
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 96.dp).graphicsLayer { alpha = progress() },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, style = HoshinoTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null && !scrollable) Text(subtitle, style = HoshinoTheme.type.footnote, color = c.text3, maxLines = 1)
            }
        }
        Hairline(Modifier.graphicsLayer { alpha = progress() })
        val body = Modifier.fillMaxWidth().weight(1f)
        if (scrollable) {
            Column(body.verticalScroll(scroll).navigationBarsPadding().padding(bottom = 32.dp)) {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 6.dp).graphicsLayer { alpha = 1f - progress() * 0.9f }) {
                    Text(title, style = HoshinoTheme.type.largeTitle, color = c.text, modifier = Modifier.semantics { heading() })
                    if (subtitle != null) Text(subtitle, style = HoshinoTheme.type.body, color = c.text2, modifier = Modifier.padding(top = 4.dp))
                }
                Column(Modifier.appear(key = title)) { app.hoshino.harness.ui.diy.DiySlot("page.$title"){content()} }
            }
        } else {
            Column(body.appear(key = title)){app.hoshino.harness.ui.diy.DiySlot("page.$title"){content()}}
        }
    }
}

/**
 * 空状态（Mika ChatEmptyState / apple.com 的留白）：淡强调色圆底 + 图标轻轻浮动，标题 + 说明，淡入上移。
 */
@Composable
fun EmptyState(title: String, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    Column(modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 32.dp).appear(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icon != null) {
            val float = if (motion.enabled) {
                val tr = rememberInfiniteTransition(label = "empty-float")
                tr.animateFloat(-1f, 1f, infiniteRepeatable(tween(2600, easing = HoshinoMotion.Standard), RepeatMode.Reverse), label = "empty-y")
            } else null
            Box(
                Modifier.size(76.dp).graphicsLayer { translationY = (float?.value ?: 0f) * 3.dp.toPx() }
                    .then(if (HoshinoTheme.ambientGlass) Modifier.glassSurface(CircleShape, c.fill)
                        else Modifier.clip(CircleShape).background(c.fill)),
                contentAlignment = Alignment.Center,
            ) {
                HIcon(icon, size = 32.dp, tint = c.accent)
            }
            Spacer(Modifier.height(18.dp))
        }
        Text(title, style = HoshinoTheme.type.title, color = c.text, textAlign = TextAlign.Center)
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(subtitle, style = HoshinoTheme.type.caption, color = c.text2, textAlign = TextAlign.Center)
        }
    }
}

/** 底部弹层：从下滑入，20 圆角，无投影 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    topChrome: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HoshinoTheme.colors
    val glass = HoshinoTheme.ambientGlass
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = HoshinoShapes.sheet,
        containerColor = if (glass) Color.Transparent else c.surface,
        contentColor = c.text,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (c.isDark) 0.6f else 0.32f),
        dragHandle = if (glass) null else topChrome ?: { HSheetHandle() },
    ) {
        val body: @Composable ColumnScope.() -> Unit = {
            if (title != null) {
                Text(title, style = HoshinoTheme.type.headline, color = c.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() })
            }
            content()
        }
        // Draw the glass in the translated sheet content, not outside Material's anchored drag modifier.
        if (glass) {
            Column(Modifier.fillMaxWidth()
                .relayGlassWindowLight()
                .glassSurface(HoshinoShapes.sheet, c.surface, emphasized = true)
                .navigationBarsPadding().padding(bottom = 12.dp),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).semantics {
                    dismiss("关闭底部面板") {
                        scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) onDismiss() }
                        true
                    }
                }) { HSheetHandle() }
                Column(Modifier.fillMaxWidth().appear(distance = 10.dp), content = body)
            }
        } else {
            // m2.22：面板内容在弹层上滑时再淡入上移一小段（错峰感），只动 graphicsLayer。
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp).appear(distance = 10.dp), content = body)
        }
    }
}

@Composable
private fun HSheetHandle() {
    val c = HoshinoTheme.colors
    Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 38.dp, height = 5.dp).clip(HoshinoShapes.pill).background(c.text3.copy(alpha = 0.45f)))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String = "确定",
    onConfirm: () -> Unit,
    dismissText: String = "取消",
    danger: Boolean = false,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val c = HoshinoTheme.colors
    if (HoshinoTheme.ambientGlass) {
        BasicAlertDialog(onDismissRequest = onDismiss) {
            Column(
                modifier = Modifier
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .relayGlassWindowLight()
                    .liquidDialogEnter()
                    .glassSurface(HoshinoShapes.large, c.surface, emphasized = true)
                    .padding(24.dp),
            ) {
                Text(title, style = HoshinoTheme.type.headline, color = if (danger) c.danger else c.text,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(12.dp))
                CompositionLocalProvider(LocalContentColor provides c.text) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                }
                Spacer(Modifier.height(16.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (dismissText.isNotEmpty()) HButton(dismissText, onDismiss, style = BtnStyle.Ghost, compact = true)
                    HButton(confirmText, onConfirm, style = if (danger) BtnStyle.Danger else BtnStyle.Primary,
                        enabled = confirmEnabled, compact = true)
                }
            }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        tonalElevation = 0.dp,
        shape = HoshinoShapes.large,
        title = { Text(title, style = HoshinoTheme.type.headline, color = if (danger) c.danger else c.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) },
        confirmButton = {
            HButton(confirmText, onConfirm, style = if (danger) BtnStyle.Danger else BtnStyle.Primary, enabled = confirmEnabled, compact = true)
        },
        dismissButton = if (dismissText.isEmpty()) null else {
            { HButton(dismissText, onDismiss, style = BtnStyle.Ghost, compact = true) }
        },
    )
}

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String = "",
    mono: Boolean = false,
    hint: String? = null,
) {
    var text by remember { mutableStateOf(initial) }
    HDialog(title = title, onDismiss = onDismiss, onConfirm = { onConfirm(text.trim()) }, confirmEnabled = text.isNotBlank()) {
        HTextField(text, { text = it }, placeholder = placeholder, mono = mono, hint = hint)
    }
}

/** 运行中文字微光（全局唯一允许的渐变） */
@Composable
fun ShimmerText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -200f,
        targetValue = 600f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX",
    )
    val brush = Brush.linearGradient(
        colors = listOf(c.text3, c.text, c.text3),
        start = Offset(x, 0f),
        end = Offset(x + 200f, 0f),
    )
    Text(text, modifier = modifier, style = style.copy(brush = brush), maxLines = 1)
}

// ---------------------------------------------------------------- 工具函数

fun relativeTime(ts: Long, now: Long = System.currentTimeMillis()): String {
    if(ts<=0)return "未知"
    val d = (now - ts).coerceAtLeast(0) / 1000
    return when {
        d < 60 -> "刚刚"
        d < 3600 -> "${d / 60} 分钟前"
        d < 86_400 -> "${d / 3600} 小时前"
        d < 7 * 86_400 -> "${d / 86_400} 天前"
        d < 30 * 86_400 -> "${d / (7 * 86_400)} 周前"
        else -> java.text.SimpleDateFormat("M月d日", Locale.CHINA).format(java.util.Date(ts))
    }
}

fun futureTime(ts: Long?): String {
    if (ts == null) return "—"
    return java.text.SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(java.util.Date(ts))
}

fun formatTokens(n: Int): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000f)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1_000f)
    else -> n.toString()
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}
