package app.hoshino.harness.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Geometry of the visual lens only. Hit areas and the selected value remain the caller's. */
internal data class LiquidTabFrame(
    val position: Float,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val traveling: Boolean = false,
    val opticalMix: Float = 0f,
    val landingLight: Float = 0f,
)

internal data class LiquidTabTouch(val modifier: Modifier, val follow: State<Float?>)

private class LiquidTabDown(val index: Int, val x: Float)

private data class LiquidTabPointer(val down: LiquidTabDown, val x: Float, val moved: Boolean = false)

private data class LiquidTabLease(val down: LiquidTabDown, val press: PressInteraction.Press, val selectedAtDown: Boolean)

/**
 * Attach to the exact option row, with one existing [InteractionSource] per native selectable.
 * This is a visual observer only: activation still requires the selectable's own Press, and
 * up/cancel/consumed movement removes the visual goal. A cancelled drag does not choose a tab.
 */
@Composable
internal fun rememberLiquidTabTouch(
    interactions: List<InteractionSource>,
    selectedIndex: Int,
    optionWidth: Float,
    enabled: Boolean = true,
): LiquidTabTouch {
    val active = enabled && HoshinoTheme.allowsLiquid(LiquidSurface.ThemeSelection) && HoshinoTheme.motion.durationScale > 0f &&
        interactions.isNotEmpty() && optionWidth.isFinite() && optionWidth > 0f
    val selected = rememberUpdatedState(selectedIndex)
    val pointer = remember(active, interactions, optionWidth) { mutableStateOf<LiquidTabPointer?>(null) }
    val lease = remember(pointer) { mutableStateOf<LiquidTabLease?>(null) }
    val follow = remember(pointer) {
        derivedStateOf {
            val p = pointer.value
            val l = lease.value
            if (p == null || l == null || l.down !== p.down) null
            else LiquidPhysics.tabTouchGoal(p.down.x, p.x, optionWidth, interactions.size, l.selectedAtDown, p.moved)
        }
    }
    if (!active) return LiquidTabTouch(Modifier, follow)
    LaunchedEffect(pointer) {
        coroutineScope {
            interactions.forEachIndexed { index, source ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    source.interactions.collect { event ->
                        when (event) {
                            is PressInteraction.Press -> pointer.value?.down?.takeIf { it.index == index }?.let { down ->
                                lease.value = LiquidTabLease(down, event, down.index == selected.value)
                            }
                            is PressInteraction.Release -> if (lease.value?.press === event.press) lease.value = null
                            is PressInteraction.Cancel -> if (lease.value?.press === event.press) lease.value = null
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
    val density = LocalDensity.current.density
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return LiquidTabTouch(Modifier.observeLiquidTabPointer(pointer, density, optionWidth, interactions.size, rtl), follow)
}

private fun Modifier.observeLiquidTabPointer(
    output: MutableState<LiquidTabPointer?>,
    density: Float,
    optionWidth: Float,
    count: Int,
    rtl: Boolean,
): Modifier = pointerInput(output, density, optionWidth, count, rtl) {
    awaitEachGesture {
        // Initial establishes identity before the child can emit its ordinary Main-pass Press.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val p = down.position
        if (p.x !in 0f..size.width.toFloat() || p.y !in 0f..size.height.toFloat()) return@awaitEachGesture
        fun toTrackX(physicalX: Float): Float = if (rtl) (size.width - physicalX) / density else physicalX / density
        val x = toTrackX(p.x)
        val token = LiquidTabDown((x / optionWidth).toInt().coerceIn(0, count - 1), x)
        output.value = LiquidTabPointer(token, x)
        var engaged = false
        try {
            while (true) {
                val finger = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
                val moved = finger.position != finger.previousPosition
                // A parent scroll has already had Main pass; never consume or claim its move.
                if (!finger.pressed || (moved && finger.isConsumed)) break
                if (moved) {
                    val now = toTrackX(finger.position.x)
                    engaged = LiquidPhysics.tabMoved(x, now, engaged)
                    if (engaged) output.value = LiquidTabPointer(token, now, moved = true)
                }
            }
        } finally {
            output.value = null
        }
    }
}

/**
 * Port of glass-lens.tsx travel: position uses SPRINGS.slide, while the separate PRESS spring
 * opens the body until it is within 6% of its option. An existing non-capturing control can
 * supply a bounded finger position (same units as target) to use SPRINGS.drag. This helper
 * never takes a tap, drag, arrow, or focus decision away from the underlying control.
 */
@Composable
internal fun rememberLiquidTabFlight(
    target: Float,
    optionWidth: Float,
    follow: Float? = null,
    enabled: Boolean = true,
    followState: State<Float?>? = null,
): State<LiquidTabFrame> {
    val motionScale = HoshinoTheme.motion.durationScale
    val targetValue = target.takeIf(Float::isFinite) ?: 0f
    val latestTarget = rememberUpdatedState(targetValue)
    val latestFollow = rememberUpdatedState(follow)
    // A real geometry change (rotation, a different number of options) establishes a new resting
    // coordinate. Retargeting within the same track keeps the incoming velocity instead.
    val position = remember(optionWidth) { LiquidPhysics.Spring(targetValue.toDouble()) }
    val press = remember(optionWidth) { LiquidPhysics.Spring() }
    val frame = remember(optionWidth) { mutableStateOf(LiquidTabFrame(targetValue)) }
    LaunchedEffect(optionWidth, followState, enabled, motionScale) {
        if (!enabled || motionScale <= 0f || !optionWidth.isFinite() || optionWidth <= 0f) {
            snapshotFlow { latestTarget.value }.collect { current ->
                position.x = current.toDouble()
                position.v = 0.0
                press.x = 0.0
                press.v = 0.0
                frame.value = LiquidTabFrame(current)
            }
            return@LaunchedEffect
        }
        fun following() = (followState?.value ?: latestFollow.value)?.takeIf(Float::isFinite)
        coroutineScope {
            val landing = LiquidPhysics.TabLanding()
            var wasTraveling = false
            var animation: Job? = null
            snapshotFlow { latestTarget.value to following() }.collect { (rest, finger) ->
                if (animation?.isActive == true) return@collect
                if (finger == null && position.x == rest.toDouble() && position.v == 0.0 &&
                    press.x == 0.0 && press.v == 0.0) return@collect
                animation = launch {
                    // A single frame clock for a stream of pointer retargets. Restarting a job
                    // per move advances by a fictitious 60 Hz tick and looks jerky at 120 Hz.
                    var previous: Long? = null
                    do {
                        val moving = withFrameNanos { now ->
                            val dt = (previous?.let { (now - it) / 1_000_000_000.0 } ?: (1.0 / 120))
                                .coerceIn(0.0, 1.0 / 30) / motionScale
                            previous = now
                            val followNow = following()
                            val goal = (followNow ?: latestTarget.value).toDouble()
                            val tuning = if (followNow == null) LiquidPhysics.Slide else LiquidPhysics.Drag
                            val glide = LiquidPhysics.stepSpring(position, goal, tuning, dt)
                            val traveling = followNow == null && LiquidPhysics.isTabTraveling(position.x, goal, optionWidth)
                            val air = LiquidPhysics.stepSpring(
                                press, if (followNow != null || traveling) 1.0 else 0.0, LiquidPhysics.Press, dt,
                            )
                            val light = landing.step(wasTraveling && !traveling && followNow == null, dt)
                            wasTraveling = traveling
                            val scale = LiquidPhysics.tabScale(press.x)
                            frame.value = LiquidTabFrame(
                                position.x.toFloat(), scale.x, scale.y, traveling,
                                press.x.coerceIn(0.0, 1.0).toFloat(), landing.amount,
                            )
                            glide || air || light
                        }
                    } while (moving)
                }
            }
        }
    }
    return frame
}
