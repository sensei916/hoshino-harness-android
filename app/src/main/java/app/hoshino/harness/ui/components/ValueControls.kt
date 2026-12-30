package app.hoshino.harness.ui.components

import app.hoshino.harness.appearance.LiquidSurface
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import app.hoshino.harness.ui.theme.HoshinoMotion
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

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
