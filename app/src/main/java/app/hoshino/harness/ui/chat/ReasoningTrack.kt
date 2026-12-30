package app.hoshino.harness.ui.chat

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.ActualLensTrack
import app.hoshino.harness.appearance.ActualTrackTicks
import app.hoshino.harness.appearance.ActualTrackTint
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.components.ThumbOptics
import app.hoshino.harness.ui.components.drawLiquidThumb
import app.hoshino.harness.ui.components.drawThumbTrack
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 档名：普通档墨色；Max 流光；Ultra 彩色渐变（进入时流动一次）。 */
@Composable
internal fun LevelName(value: ReasoningEffort, shimmer: State<Float>, burst: Float) {
    val c = HoshinoTheme.colors
    val style = HoshinoTheme.type.headline
    val special = value == ReasoningEffort.Max || value == ReasoningEffort.Ultra
    Text(
        value.label, style = style, color = c.text,
        modifier = if (!special) Modifier else Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (value == ReasoningEffort.Ultra) {
                    drawRect(ReasoningSliderStyle.rainbowBrush(size.width * 1.6f, shift = (1f - burst) * 0.6f), blendMode = BlendMode.SrcAtop)
                } else {
                    val p = shimmer.value
                    if (p >= 0f) {
                        val x = -size.width + p * size.width * 3f
                        drawRect(Brush.linearGradient(listOf(Color.Transparent, c.accent.copy(alpha = 0.85f), Color.Transparent), Offset(x, 0f), Offset(x + size.width * 0.9f, size.height)), blendMode = BlendMode.SrcAtop)
                    }
                }
            },
    )
}

internal fun DrawScope.drawTrack(
    pos: Float, n: Int, pad: Float, enabled: Boolean, value: ReasoningEffort,
    c: app.hoshino.harness.ui.theme.HoshinoColors, shimmer: Float, burst: Float, press: Float, optics: ThumbOptics,
) {
    val cy = size.height / 2
    val h = 4.dp.toPx()
    val left = pad; val right = size.width - pad
    val thumbX = left + (right - left) * (pos / (n - 1))
    if (right <= left) return
    val field = if (optics != ThumbOptics.Solid) {
        val ink = if (enabled) c.primary else c.text3
        val fill = (thumbX - left).coerceAtLeast(0f)
        val tickOn = (if (value == ReasoningEffort.Ultra && enabled) Color.White else c.onPrimary).copy(alpha = .9f)
        val tickOff = c.text3.copy(alpha = .55f)
        val tint = when {
            value == ReasoningEffort.Ultra && enabled -> ActualTrackTint(kind = 1, shift = (1f - burst) * .8f)
            value == ReasoningEffort.Max && enabled && shimmer >= 0f ->
                ActualTrackTint(kind = 2, shimmer = shimmer, highlight = c.accent.copy(alpha = .9f).toArgb())
            else -> ActualTrackTint()
        }
        ActualLensTrack(c.surface.toArgb(), c.fill.toArgb(), ink.toArgb(),
            left, right - left, left, fill, cy, h, magnification = .33f,
            ticks = ActualTrackTicks(n, left, right, 1.6.dp.toPx(), thumbX, tickOn.toArgb(), tickOff.toArgb()), tint = tint)
    } else null
    if (field != null) drawThumbTrack(field)
    else {
        // 底轨
        drawRoundRect(c.fill, Offset(left, cy - h / 2), Size(right - left, h), CornerRadius(h / 2))
        // 已选段：墨色；Ultra 彩色；Max 墨色 + 流光
        val filled = Size((thumbX - left).coerceAtLeast(0f), h)
        val ink = if (enabled) c.primary else c.text3
        when {
            value == ReasoningEffort.Ultra && enabled -> drawRoundRect(ReasoningSliderStyle.rainbowBrush(right - left, shift = (1f - burst) * 0.8f), Offset(left, cy - h / 2), filled, CornerRadius(h / 2))
            else -> drawRoundRect(ink, Offset(left, cy - h / 2), filled, CornerRadius(h / 2))
        }
        if (value == ReasoningEffort.Max && shimmer >= 0f && enabled) {
            val span = (right - left) * 0.45f
            val x = left - span + shimmer * (filled.width + span * 2)
            drawRoundRect(Brush.linearGradient(listOf(Color.Transparent, c.accent.copy(alpha = 0.9f), Color.White.copy(alpha = 0.9f), c.accent.copy(alpha = 0.9f), Color.Transparent), Offset(x, 0f), Offset(x + span, 0f)),
                Offset(left, cy - h / 2), filled, CornerRadius(h / 2))
        }
        // 刻度点
        for (i in 0 until n) {
            val x = left + (right - left) * i / (n - 1)
            val on = x <= thumbX + 0.5f
            drawCircle(if (on) (if (value == ReasoningEffort.Ultra && enabled) Color.White.copy(alpha = 0.9f) else c.onPrimary.copy(alpha = 0.9f)) else c.text3.copy(alpha = 0.55f), radius = 1.6.dp.toPx(), center = Offset(x, cy))
        }
    }
    // Ultra 进入：脉冲环 + 粒子（一次性，burst 0→1）
    if (value == ReasoningEffort.Ultra && enabled && burst < 1f) {
        val ringR = 11.dp.toPx() + 22.dp.toPx() * burst
        drawCircle(ReasoningSliderStyle.rainbowBrush(ringR * 2, shift = burst), radius = ringR, center = Offset(thumbX, cy), alpha = (1f - burst) * 0.7f, style = Stroke(1.5.dp.toPx()))
        val colors = ReasoningSliderStyle.rainbow
        for (k in 0 until 12) {
            val a = (k / 12f) * 2 * PI + 0.3
            val d = 10.dp.toPx() + 30.dp.toPx() * burst
            val r = 2.dp.toPx() * (1f - burst * 0.7f)
            drawCircle(colors[k % colors.size], radius = r, center = Offset(thumbX + (cos(a) * d).toFloat(), cy + (sin(a) * d * 0.55).toFloat()), alpha = (1f - burst))
        }
    }
    // 拇指：白底 + 发丝描边（m2.29 不加阴影）；Max 墨色细环、Ultra 彩色细环
    val r = 11.dp.toPx()
    if (field != null && drawLiquidThumb(field, thumbX, cy, r * 2f, r * 2f, 62.dp.toPx(), 32.dp.toPx(), press, optics)) return
    drawCircle(c.surface, radius = r, center = Offset(thumbX, cy))
    when {
        value == ReasoningEffort.Ultra && enabled -> drawCircle(Brush.sweepGradient(ReasoningSliderStyle.rainbow + ReasoningSliderStyle.rainbow.first(), Offset(thumbX, cy)), radius = r - 0.75.dp.toPx(), center = Offset(thumbX, cy), style = Stroke(1.5.dp.toPx()))
        value == ReasoningEffort.Max && enabled -> drawCircle(c.primary, radius = r - 0.75.dp.toPx(), center = Offset(thumbX, cy), style = Stroke(1.5.dp.toPx()))
        else -> drawCircle(c.edge, radius = r - 0.5.dp.toPx(), center = Offset(thumbX, cy), style = Stroke(1.dp.toPx()))
    }
    if (abs(pos - pos.roundToInt()) < 0.01f && (value == ReasoningEffort.Max || value == ReasoningEffort.Ultra) && enabled)
        drawCircle(if (value == ReasoningEffort.Ultra) ReasoningSliderStyle.rainbow[4] else c.primary, radius = 3.dp.toPx(), center = Offset(thumbX, cy))
}

/** 输入栏发送键外的细环：Max 墨蓝细环、Ultra 彩色细环（静态，draw 阶段）。 */
fun Modifier.reasoningRing(level: ReasoningEffort, accent: Color): Modifier = when (level) {
    ReasoningEffort.Ultra -> drawBehind {
        drawCircle(Brush.sweepGradient(ReasoningSliderStyle.rainbow + ReasoningSliderStyle.rainbow.first(), center), radius = size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
    ReasoningEffort.Max -> drawBehind {
        drawCircle(accent.copy(alpha = 0.55f), radius = size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
    else -> this
}
