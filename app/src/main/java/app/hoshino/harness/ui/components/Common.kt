package app.hoshino.harness.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import app.hoshino.harness.ui.theme.pressScale
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface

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
