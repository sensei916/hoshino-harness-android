package app.hoshino.harness.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.ActualLensTrack
import app.hoshino.harness.appearance.ActualTrackTicks
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * Android port of controls/{RangeSlider,Switch}.tsx, glass/{draw,physics}.ts.
 * Liquid Glass, Copyright (c) 2026 Bilal Abdullah Gürşen, MIT.
 * Stock widgets stay on the Original path. This layer never captures a screen.
 */
/** Only real contact expands the already-glass thumb. */
internal fun expandsLiquidThumb(motion: Boolean, enabled: Boolean, active: Boolean): Boolean = motion && enabled && active

private fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
private val switchTravel = 20.dp
private val sliderRestWidth = 22.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiquidRangeSlider(value: Float, change: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, steps: Int) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val interaction = remember { MutableInteractionSource() }
    val held by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val span = range.endInclusive - range.start
    val target = if (span > 0f) ((value - range.start) / span).coerceIn(0f, 1f) else 0f
    var finger by remember { mutableFloatStateOf(Float.NaN) }
    val active = held || dragged
    val optics = rememberThumbOptics(active)
    val engaged = expandsLiquidThumb(optics != ThumbOptics.Solid, enabled = true, active = active)
    val visualTarget = if (active && finger.isFinite()) finger else target
    val f = animateFloatAsState(visualTarget,
        if (!motion.enabled) snap() else if (active) liquidThumbFollow()
        else spring(dampingRatio = 1f, stiffness = 900f, visibilityThreshold = .001f), label = "range-thumb-follow")
    val press = animateFloatAsState(if (engaged) 1f else 0f,
        if (optics == ThumbOptics.Solid) snap() else liquidThumbPress(motion), label = "range-press")
    val insetPx = with(LocalDensity.current) { sliderRestWidth.toPx() * .5f }
    Box(Modifier.fillMaxWidth().height(52.dp).pointerInput(rtl, insetPx) {
        // This is observation only. The Material slider still owns steps, taps, keys,
        // accessibility and cancellation; the glass can follow between those steps.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fun logical(x: Float): Float {
                val left = min(insetPx, size.width * .5f)
                val v = ((x - left) / max(1f, size.width - left * 2f)).coerceIn(0f,1f)
                return if (rtl) 1f - v else v
            }
            finger = logical(down.position.x)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    finger = logical(change.position.x)
                } while (true)
            } finally { finger = Float.NaN }
        }
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val rest = min(size.width, sliderRestWidth.toPx())
            val restInset = rest*.5f
            val fraction = f.value.coerceIn(0f, 1f)
            val logical = mix(restInset, size.width - restInset, fraction)
            val x = if (rtl) size.width - logical else logical
            val trackHeight = min(size.width, 8.dp.toPx())
            val fill = if (fraction > 0f) max(trackHeight, logical) else 0f
            val fillLeft = if (rtl) size.width - fill else 0f
            val ticks = if (steps in 1..15) ActualTrackTicks(
                steps, mix(restInset, size.width-restInset, 1f/(steps+1)),
                mix(restInset, size.width-restInset, steps.toFloat()/(steps+1)), 1.dp.toPx(),
                x, c.onAccent.toArgb(), c.text3.toArgb(), rtl,
            ) else null
            val field = ActualLensTrack(c.bg.toArgb(),c.line.toArgb(),c.accent.toArgb(),
                0f,size.width,fillLeft,fill,center.y,trackHeight,.29f,ticks=ticks)
            drawThumbTrack(field)
            val stretch = (abs(visualTarget - fraction) * 4f).coerceAtMost(.10f) *
                if (motion == MotionLevel.Subtle) 0f else 1f
            val visible = drawLiquidThumb(field, x, center.y, rest,rest,
                60.dp.toPx() * (1f + stretch), 34.dp.toPx() * (1f - stretch*.46f),
                press.value, optics)
            if (!visible) drawCircle(c.text, radius = rest/2f, center = Offset(x,center.y))
            if (focused) drawCircle(c.accent, radius = rest*.5f + 1.5.dp.toPx(),
                center = Offset(x,center.y), style = Stroke(1.dp.toPx()))
        }
        Slider(value, change, Modifier.fillMaxWidth(), valueRange = range, steps = steps,
            interactionSource = interaction,
            thumb = { Spacer(Modifier.size(sliderRestWidth, 22.dp)) },
            track = { Spacer(Modifier.fillMaxWidth().height(8.dp)) })
    }
}

@Composable
internal fun LiquidSwitch(checked: Boolean, change: (Boolean) -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val travel = with(LocalDensity.current) { switchTravel.toPx() }
    val flick = with(LocalDensity.current) { 110.dp.toPx() }
    val interaction = remember { MutableInteractionSource() }
    val held by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    var drag by remember { mutableFloatStateOf(Float.NaN) }
    val dragging = drag.isFinite()
    val target = if (checked) 1f else 0f
    val pos = animateFloatAsState(if (dragging) drag else target,
        if (!motion.enabled) snap() else if (dragging) liquidThumbFollow()
        else spring(dampingRatio = if (motion == MotionLevel.Subtle) .94f else .70f, stiffness = 225f, visibilityThreshold = .001f),
        label = "switch-travel")
    val active = held || dragging
    val profile = rememberThumbOptics(active)
    val optics = if (enabled) profile else ThumbOptics.Solid
    val press = animateFloatAsState(if (expandsLiquidThumb(optics != ThumbOptics.Solid, enabled, active)) 1f else 0f,
        if (optics == ThumbOptics.Solid) snap() else liquidThumbPress(motion), label = "switch-press")
    val currentChecked by rememberUpdatedState(checked)
    val currentChange by rememberUpdatedState(change)
    fun delta(dx: Float) = (if (rtl) -dx else dx) / travel
    Box(modifier.size(width = 60.dp, height = 48.dp)
        .pointerInput(enabled, rtl, travel, flick) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val initial = if (currentChecked) 1f else 0f
                val velocity = VelocityTracker()
                val touchSlop = viewConfiguration.touchSlop
                var horizontal = false
                var travelFraction = 0f
                try {
                    while (true) {
                        // Establish horizontal intent before toggleable/parent-scroll handle
                        // Main; until then this observer never consumes a press or a move.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        if (!change.pressed) {
                            if (horizontal && change.previousPressed) {
                                change.consume()
                                val speed = velocity.calculateVelocity().x * (if (rtl) -1f else 1f)
                                val reached = initial + travelFraction
                                val next = if (initial == 0f) {
                                    reached >= .5f || (travelFraction > .12f && speed >= flick)
                                } else {
                                    !(reached <= .5f || (travelFraction < -.12f && speed <= -flick))
                                }
                                if (currentChecked != next) currentChange(next)
                            }
                            break
                        }
                        if (event.changes.any { it.id != down.id && it.pressed }) break
                        val offset = change.position - down.position
                        if (!horizontal) {
                            if (abs(offset.y) >= touchSlop && abs(offset.y) >= abs(offset.x)) break
                            if (abs(offset.x) < touchSlop || abs(offset.x) < abs(offset.y)) continue
                            horizontal = true
                        }
                        change.consume()
                        velocity.addPosition(change.uptimeMillis, change.position)
                        travelFraction = delta(offset.x)
                        drag = (initial + travelFraction).coerceIn(0f, 1f)
                    }
                } finally { drag = Float.NaN }
            }
        }
        .toggleable(checked, interaction, indication = null, enabled = enabled, role = Role.Switch, onValueChange = change)) {
        Canvas(Modifier.matchParentSize()) {
            val logical = pos.value.coerceIn(-.08f, 1.08f)
            val t = logical.coerceIn(0f, 1f)
            val w = 52.dp.toPx()
            val trackLeft = (size.width - w) / 2f
            val x = center.x + (if (rtl) 1f - logical else logical).minus(.5f) * travel
            val base = if (enabled) lerp(c.line, c.accent, t) else lerp(c.surface2, c.accentSoft, t)
            val trackHeight = 30.dp.toPx()
            val field = ActualLensTrack(c.surface.toArgb(),base.toArgb(),base.toArgb(),
                trackLeft,w,0f,0f,center.y,trackHeight,.20f,switch=true)
            drawThumbTrack(field)
            val rest = mix(18.dp.toPx(), 24.dp.toPx(), t)
            val ink = Color.White.copy(alpha = if (enabled) 1f else .56f)
            val visible = drawLiquidThumb(field, x, center.y, rest,rest,
                40.dp.toPx(), 36.dp.toPx(), press.value, optics)
            if (!visible) drawCircle(ink, radius = rest*.5f, center = Offset(x,center.y))
            if (focused) drawCircle(c.accent, radius = rest*.5f + 1.dp.toPx(),
                center = Offset(x,center.y), style = Stroke(1.dp.toPx()))
        }
    }
}
