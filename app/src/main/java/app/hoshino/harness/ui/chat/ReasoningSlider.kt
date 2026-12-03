package app.hoshino.harness.ui.chat

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.ReasoningMap
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.LocalMotion
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * m2.32 推理等级滑块（照 Claude Code `/effort` 与 `/model` 里的离散滑块：左右调档、回车确认 → 手机上是拖动或点按、松手吸附）。
 * - 7 个刻度：关 / 低 / 中 / 高 / 超高 / Max / Ultra；拖动跨过刻度时轻触觉（CLOCK_TICK），松手弹簧吸附；点按直接跳档；
 *   接实体键盘时 ←/→ 调档（Claude Code 同款）。读屏按「滑块」朗读当前档与说明。
 * - 特效只在 draw / graphicsLayer 阶段做，不触发重组布局：
 *   Max = 已选轨道与档名上一道流光（shimmer，2.4s 一趟，仅在滑块可见且停在 Max 时跑）；
 *   Ultra = 进入时一次性彩色流动 + 脉冲环 + 12 颗粒子（约 1.1s），之后静态彩色渐变，零持续开销。
 * - 尊重系统「移除动画」和 App 动效强度（LocalMotion = 关闭 → 全部静态）。
 */
object ReasoningSliderStyle {
    /** Ultra 彩色（取自 Radix 色板的 9 号色，饱和但不刺眼；参考 Claude Code ultrathink 的彩虹高亮）。 */
    val rainbow = listOf(Color(0xFFE5484D), Color(0xFFF76B15), Color(0xFFFFC53D), Color(0xFF30A46C), Color(0xFF0090FF), Color(0xFF8E4EC6))
    fun rainbowBrush(width: Float, shift: Float = 0f): Brush {
        val colors = rainbow + rainbow.first()
        // Repeated：流动时整条轨道始终是完整色谱，不会被钳成末端单色。
        return Brush.linearGradient(colors, start = Offset(-width * shift, 0f), end = Offset(width * (1f - shift), 0f), tileMode = androidx.compose.ui.graphics.TileMode.Repeated)
    }
}

/** 刻度 i（0..n-1）在宽 [w] 的轨道上的 x。 */
internal fun stopX(i: Int, n: Int, w: Float, pad: Float): Float = pad + (w - 2 * pad) * i / (n - 1).coerceAtLeast(1)
/** 位置 x → 最近刻度。 */
internal fun nearestStop(x: Float, n: Int, w: Float, pad: Float): Int = (((x - pad) / (w - 2 * pad).coerceAtLeast(1f)) * (n - 1)).roundToInt().coerceIn(0, n - 1)

@Composable
fun ReasoningSlider(
    value: ReasoningEffort,
    onChange: (ReasoningEffort) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** 当前模型是否原生支持推理参数（决定说明行写「reasoning_effort=…」还是「深度思考提示词」）。 */
    native: Boolean = true,
    protocol: app.hoshino.harness.core.ProviderProtocol? = null,
    levels: List<String> = emptyList(),
) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val motion = LocalMotion.current
    val view = LocalView.current
    val stops = ReasoningMap.stops
    val n = stops.size
    val index = stops.indexOf(value).coerceAtLeast(0)
    val latest by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val scope = rememberCoroutineScope()
    // 拇指位置（0..n-1 的连续值）：拖动跟手，松手 / 点按 / 外部改值时弹簧吸附到整数刻度。
    val pos = remember { Animatable(index.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(index) { if (!dragging) { if (motion.enabled) pos.animateTo(index.toFloat(), androidx.compose.animation.core.spring(0.78f, 700f)) else pos.snapTo(index.toFloat()) } }
    fun tick() { if (enabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun commit(i: Int) { val e = stops[i]; if (e != latest) { tick(); change(e) } }

    // ---- 特效时钟（只在需要时存在）----
    val maxShimmer: State<Float> = if (value == ReasoningEffort.Max && motion.enabled && enabled) {
        rememberInfiniteTransition(label = "max-shimmer").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "shimmer")
    } else remember { mutableFloatStateOf(-1f) }
    val ultraBurst = remember { Animatable(1f) }
    LaunchedEffect(value) {
        if (value == ReasoningEffort.Ultra && motion.enabled && enabled) { ultraBurst.snapTo(0f); ultraBurst.animateTo(1f, tween(1100, easing = androidx.compose.animation.core.FastOutSlowInEasing)) } else ultraBurst.snapTo(1f)
    }

    Column(modifier.semantics {
        contentDescription = "推理等级"
        stateDescription = "${value.label}，${ReasoningMap.describe(value)}"
        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..(n - 1).toFloat(), n - 2)
        setProgress { v -> val i = v.roundToInt().coerceIn(0, n - 1); commit(i); true }
    }) {
        // 当前档名（Max 流光 / Ultra 彩色）+ 一句说明
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            LevelName(value, maxShimmer, ultraBurst.value)
            Spacer(Modifier.width(8.dp))
            Text(ReasoningMap.describe(value), style = t.caption, color = c.text2, maxLines = 2, modifier = Modifier.weight(1f).padding(bottom = 2.dp))
        }
        Spacer(Modifier.height(10.dp))
        BoxWithConstraints(Modifier.fillMaxWidth().height(36.dp)) {
            val wPx = constraints.maxWidth.toFloat()
            val padPx = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.toPx() }
            Box(
                Modifier.fillMaxWidth().height(36.dp)
                    .focusable(enabled)
                    .onKeyEvent { e ->
                        if (!enabled || e.type != KeyEventType.KeyDown) false
                        else when (e.key) { Key.DirectionLeft -> { if (index > 0) commit(index - 1); true }; Key.DirectionRight -> { if (index < n - 1) commit(index + 1); true }; else -> false }
                    }
                    .pointerInput(enabled, wPx) {
                        if (!enabled) return@pointerInput
                        detectTapGestures { o -> commit(nearestStop(o.x, n, wPx, padPx)) }
                    }
                    .pointerInput(enabled, wPx) {
                        if (!enabled) return@pointerInput
                        var last = index
                        detectHorizontalDragGestures(
                            onDragStart = { o -> dragging = true; last = nearestStop(o.x, n, wPx, padPx); scope.launch { pos.snapTo(((o.x - padPx) / (wPx - 2 * padPx) * (n - 1)).coerceIn(0f, (n - 1).toFloat())) } },
                            onDragEnd = { dragging = false; val i = pos.value.roundToInt().coerceIn(0, n - 1); commit(i); scope.launch { pos.animateTo(i.toFloat(), androidx.compose.animation.core.spring(0.78f, 700f)) } },
                            onDragCancel = { dragging = false; scope.launch { pos.animateTo(stops.indexOf(latest).toFloat()) } },
                        ) { ev, dx ->
                            ev.consume()
                            val next = (pos.value + dx / ((wPx - 2 * padPx) / (n - 1))).coerceIn(0f, (n - 1).toFloat())
                            scope.launch { pos.snapTo(next) }
                            val i = next.roundToInt()
                            // 拖过刻度：轻触觉 + 即时换档（档名与说明跟着变），与 Claude Code 方向键逐档的手感一致。
                            if (i != last) { last = i; commit(i) }
                        }
                    }
                    .drawBehind { drawTrack(pos.value, n, padPx, enabled, value, c, maxShimmer.value, ultraBurst.value) },
            )
        }
        // 刻度名
        BoxWithConstraints(Modifier.fillMaxWidth().height(18.dp)) {
            val w = maxWidth
            stops.forEachIndexed { i, e ->
                val center = 12.dp + (w - 24.dp) * (i.toFloat() / (n - 1))
                val sel = i == index
                // 每个刻度名放进同高的居中盒子：中英文字形基线不同，直接排会高低不齐。
                Box(Modifier.width(44.dp).height(18.dp).graphicsLayer { translationX = (center - 22.dp).toPx() }, contentAlignment = Alignment.Center) {
                    Text(
                        e.label, style = t.footnote.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, textAlign = TextAlign.Center, platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false), lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both)),
                        color = if (!enabled) c.text3 else if (sel) c.text else c.text3, maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(ReasoningMap.effect(value, native, protocol, levels), style = t.footnote, color = c.text3, maxLines = 2)
    }
}

/** 档名：普通档墨色；Max 流光；Ultra 彩色渐变（进入时流动一次）。 */
@Composable
private fun LevelName(value: ReasoningEffort, shimmer: State<Float>, burst: Float) {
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

private fun DrawScope.drawTrack(
    pos: Float, n: Int, pad: Float, enabled: Boolean, value: ReasoningEffort,
    c: app.hoshino.harness.ui.theme.HoshinoColors, shimmer: Float, burst: Float,
) {
    val cy = size.height / 2
    val h = 4.dp.toPx()
    val left = pad; val right = size.width - pad
    val thumbX = left + (right - left) * (pos / (n - 1))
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
