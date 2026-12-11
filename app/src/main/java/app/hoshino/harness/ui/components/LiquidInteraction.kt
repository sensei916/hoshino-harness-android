package app.hoshino.harness.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import app.hoshino.harness.appearance.LensUnderlay
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.clearLiquidEdge
import app.hoshino.harness.ui.theme.glassSurfaceWithTrack
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native port of Liquid Glass UI's MIT sources:
 * src/engine.ts (stepSpring, SPRINGS, LIGHT, PULL), src/glass-layer.tsx (press/hover geometry),
 * and src/controls/glass/physics.ts (bounded press interpolation). See THIRD_PARTY_NOTICES.md.
 * Use Double as the source does; only convert when handing positions to Compose drawings.
 */
internal object LiquidPhysics {
    data class Spring(var x: Double = 0.0, var v: Double = 0.0)
    data class Tuning(val omega: Double, val zeta: Double)
    data class Scale(val x: Float, val y: Float)

    val Press = Tuning(16.0, 0.6)
    val HoverX = Tuning(17.0, 0.42)
    val HoverY = Tuning(12.0, 0.34)
    val Slide = Tuning(14.0, 0.75)
    val Drag = Tuning(40.0, 0.999)
    val LightRise = Tuning(2.0 * PI / 0.24, 0.8)
    val LightFade = Tuning(2.0 * PI / 0.42, 1.0)

    /** engine.ts GLOW_BRIEF: lens arrival cue, not a second geometry spring. */
    class TabLanding {
        private val glow = Spring()
        private var hold = 0.0
        val amount: Float get() = glow.x.coerceIn(0.0, 1.0).toFloat()

        fun reset() { hold = 0.0; glow.x = 0.0; glow.v = 0.0 }

        fun step(arrived: Boolean, dt: Double): Boolean {
            if (arrived) hold = 0.05
            val lit = hold > 0.0
            hold = (hold - dt).coerceAtLeast(0.0)
            val moving = stepSpring(glow, if (lit) 1.0 else 0.0, Tuning(if (lit) 90.0 else 11.0, 1.0), dt)
            if (!lit && glow.x <= 0.004 && glow.v <= 0.0) { reset(); return false }
            return lit || moving
        }
    }

    /** Exact engine.ts closed form, including its target-scaled settled test. */
    fun stepSpring(s: Spring, target: Double, tuning: Tuning, dt: Double): Boolean {
        val (omega, zeta) = tuning
        val d = s.x - target
        if (zeta > 0.9995) {
            val b = s.v + omega * d
            val decay = exp(-omega * dt)
            s.x = target + (d + b * dt) * decay
            s.v = (s.v - omega * b * dt) * decay
        } else {
            val wd = omega * sqrt(1.0 - zeta * zeta)
            val b = (s.v + zeta * omega * d) / wd
            val decay = exp(-zeta * omega * dt)
            val cosine = cos(wd * dt)
            val sine = sin(wd * dt)
            val x = (d * cosine + b * sine) * decay
            s.x = target + x
            s.v = decay * wd * (b * cosine - d * sine) - zeta * omega * x
        }
        val scale = maxOf(1.0, abs(target))
        val settled = abs(s.x - target) < 5e-4 * scale && abs(s.v) < 0.005 * scale
        if (settled) {
            s.x = target
            s.v = 0.0
        }
        return !settled
    }

    /**
     * The upstream lens half-extents, with its host-scale transform already multiplied back in:
     * w/2 * lerp(1, pressScale, p) + h * HOVER_GROW * growX, and similarly for height.
     * Width/height are in dp, corresponding to the source's design CSS px.
     */
    fun lensScale(width: Float, height: Float, press: Double, hoverX: Double, hoverY: Double): Scale {
        val w = width.coerceAtLeast(1f).toDouble()
        val h = height.coerceAtLeast(1f).toDouble()
        val pressScale = minOf(1.08, 1.0 + 2.0 * 6.0 / w)
        val p = press.coerceIn(-0.12, 1.15)
        val k = 1.0 + (pressScale - 1.0) * p
        val grow = h * 0.08
        return Scale(
            x = (k + 2.0 * grow * hoverX / w).toFloat(),
            y = (k + 2.0 * grow * hoverY / h).toFloat(),
        )
    }

    /** glass-lens.tsx: a moving tab lens opens in two axes until it reaches its option. */
    fun tabScale(press: Double): Scale {
        val p = press.coerceIn(-0.12, 1.15)
        return Scale((1.0 + 0.12 * p).toFloat(), (1.0 + 0.35 * p).toFloat())
    }

    fun isTabTraveling(position: Double, target: Double, optionWidth: Float): Boolean =
        abs(position - target) > optionWidth.coerceAtLeast(0f) * 0.06

    /** glass-lens.tsx moves after 4 design pixels and clamps to first/last option centres. */
    fun tabTouchGoal(start: Float, x: Float, width: Float, count: Int, selectedAtDown: Boolean, moved: Boolean): Float? {
        if (!start.isFinite() || !x.isFinite() || !width.isFinite() || width <= 0f || count < 1) return null
        if (!moved) return if (selectedAtDown) width * (start / width).toInt().coerceIn(0, count - 1) else null
        return (x - width * 0.5f).coerceIn(0f, width * (count - 1))
    }

    fun tabMoved(start: Float, x: Float, hadMoved: Boolean): Boolean = hadMoved || abs(x - start) >= 4f

    /** Engine rubberBand, in paired CSS px / Android dp design units. */
    fun rubberBand(offset: Double, limit: Double, resistance: Double = 0.55): Double =
        if (limit <= 0.0) 0.0 else sign(offset) * limit * (1.0 - 1.0 / (abs(offset) * resistance / limit + 1.0))

    fun pullReach(longSide: Double): Double = if (longSide <= 72.0) {
        4.0 + 0.15 * longSide
    } else minOf(10.0, 3.0 + 0.04 * longSide)

    fun pullTuning(longSide: Double, held: Boolean): Tuning = if (held) {
        Tuning(2.0 * PI / (0.18 + 5e-4 * longSide), 1.0)
    } else Tuning(2.0 * PI / 0.5, 1.0 - 0.42)

    /** Source anisotropy; drift is zero because native drawing does not move the measured host. */
    fun pullScale(width: Double, height: Double, x: Spring, y: Spring): Scale {
        val cap = if (maxOf(width, height) <= 72.0) 0.20 else 0.12
        val kx = minOf(cap, 0.5 * abs(x.x) / width.coerceAtLeast(1.0) + 7e-5 * abs(x.v))
        val ky = minOf(cap, 0.5 * abs(y.x) / height.coerceAtLeast(1.0) + 7e-5 * abs(y.v))
        return Scale(((1.0 + kx) / sqrt(1.0 + ky)).toFloat(), ((1.0 + ky) / sqrt(1.0 + kx)).toFloat())
    }

    /** Source LIGHT radius and backdrop-dependent white mix. */
    fun lightRadiusDp(longSideDp: Float): Float = (0.9f * longSideDp).coerceIn(36f, 180f)

    fun lightStrength(pageLuminance: Float): Float {
        val t = ((pageLuminance - 0.25f) / 0.35f).coerceIn(0f, 1f)
        return 0.16f + (0.30f - 0.16f) * (t * t * (3f - 2f * t))
    }
}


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

private data class LiquidFrame(
    val touch: Offset = Offset.Unspecified,
    val press: Double = 0.0,
    val hoverX: Double = 0.0,
    val hoverY: Double = 0.0,
    val light: Double = 0.0,
    val pullX: Float = 0f,
    val pullY: Float = 0f,
    val stretch: LiquidPhysics.Scale = LiquidPhysics.Scale(1f, 1f),
)

private data class LiquidPull(
    val dx: Double,
    val dy: Double,
    val width: Double,
    val height: Double,
)

private sealed interface LiquidInput {
    data class Native(val interaction: Interaction) : LiquidInput
    data class Pointer(val pull: LiquidPull?) : LiquidInput
}

/**
 * A passive Final-pass observer only. No consume(), touch slop decision, drag gesture, click or
 * focus dispatch. The existing clickable remains the sole owner of the native Press; we stop
 * following as soon as a possible parent scroll/gesture consumes movement or the finger releases.
 */
private fun Modifier.observeLiquidPull(output: MutableStateFlow<LiquidPull?>, density: Float): Modifier =
    pointerInput(output, density) {
        awaitEachGesture {
            val begin = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val width = size.width / density.toDouble()
            val height = size.height / density.toDouble()
            val small = maxOf(width, height) <= 72.0
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val finger = event.changes.firstOrNull { it.id == begin.id } ?: break
                    if (!finger.pressed || (finger.isConsumed && finger.position != finger.previousPosition)) break
                    if (finger.position != finger.previousPosition) {
                        val x = finger.position.x / density.toDouble()
                        val y = finger.position.y / density.toDouble()
                        val dx = if (small) (finger.position.x - begin.position.x) / density.toDouble()
                            else x - x.coerceIn(0.0, width)
                        val dy = if (small) (finger.position.y - begin.position.y) / density.toDouble()
                            else y - y.coerceIn(0.0, height)
                        output.value = LiquidPull(dx, dy, width, height)
                    }
                } while (true)
            } finally {
                output.value = null
            }
        }
    }

/** One event collector; one finite frame job only when one of the source springs moves. */
@Composable
private fun rememberLiquidFrame(
    interactions: InteractionSource,
    field: Boolean,
    motionScale: Float,
    pulls: MutableStateFlow<LiquidPull?>?,
): State<LiquidFrame> {
    val frame = remember(interactions) { mutableStateOf(LiquidFrame()) }
    LaunchedEffect(interactions, field, motionScale, pulls) {
        frame.value = LiquidFrame()
        coroutineScope {
            val pressed = LinkedHashSet<PressInteraction.Press>()
            val hovered = LinkedHashSet<HoverInteraction.Enter>()
            val focused = LinkedHashSet<FocusInteraction.Focus>()
            val press = LiquidPhysics.Spring()
            val hoverX = LiquidPhysics.Spring()
            val hoverY = LiquidPhysics.Spring()
            val light = LiquidPhysics.Spring()
            val px = LiquidPhysics.Spring()
            val py = LiquidPhysics.Spring()
            var lastPull: LiquidPull? = null
            var pointerPull: LiquidPull? = null
            var touch = Offset.Unspecified
            var animation: Job? = null

            val native = interactions.interactions.map<Interaction, LiquidInput> { LiquidInput.Native(it) }
            val events = if (pulls == null) native else merge(native, pulls.map { LiquidInput.Pointer(it) })
            events.collect { event ->
                val changed = when (event) {
                    is LiquidInput.Pointer -> {
                        pointerPull = event.pull
                        if (event.pull != null) lastPull = event.pull
                        // A pointer moving before the native press (for instance prior to scroll
                        // slop) is not enough to drive the lens by itself.
                        pressed.isNotEmpty()
                    }
                    is LiquidInput.Native -> when (val interaction = event.interaction) {
                        is PressInteraction.Press -> {
                            touch = interaction.pressPosition
                            pressed.add(interaction)
                        }
                        is PressInteraction.Release -> {
                            val removed = pressed.remove(interaction.press)
                            pressed.lastOrNull()?.let { touch = it.pressPosition }
                            removed
                        }
                        is PressInteraction.Cancel -> {
                            val removed = pressed.remove(interaction.press)
                            pressed.lastOrNull()?.let { touch = it.pressPosition }
                            removed
                        }
                        is HoverInteraction.Enter -> hovered.add(interaction)
                        is HoverInteraction.Exit -> hovered.remove(interaction.enter)
                        is FocusInteraction.Focus -> focused.add(interaction)
                        is FocusInteraction.Unfocus -> focused.remove(interaction.focus)
                        else -> false
                    }
                }
                if (!changed) return@collect
                if (motionScale <= 0f) {
                    // Same choice as upstream reduced motion: stable geometry and held light only.
                    frame.value = LiquidFrame(touch = touch, light = if (pressed.isEmpty()) 0.0 else 1.0)
                    return@collect
                }
                if (animation?.isActive == true) return@collect
                animation = launch {
                    var previous: Long? = null
                    do {
                        val moving = withFrameNanos { now ->
                            val dt = (previous?.let { (now - it) / 1_000_000_000.0 } ?: (1.0 / 60))
                                .coerceIn(0.0, 1.0 / 30) / motionScale
                            previous = now
                            val down = pressed.isNotEmpty()
                            // Android also has keyboard focus, which can stand in for hover. An
                            // editor never swells: upstream GlassInput uses swell={false}.
                            val hover = !field && (hovered.isNotEmpty() || focused.isNotEmpty())
                            val a = LiquidPhysics.stepSpring(press, if (!field && down) 1.0 else 0.0, LiquidPhysics.Press, dt)
                            val b = LiquidPhysics.stepSpring(hoverX, if (hover) 1.0 else 0.0, LiquidPhysics.HoverX, dt)
                            val c = LiquidPhysics.stepSpring(hoverY, if (hover) 1.0 else 0.0, LiquidPhysics.HoverY, dt)
                            val d = LiquidPhysics.stepSpring(light, if (down) 1.0 else 0.0,
                                if (down) LiquidPhysics.LightRise else LiquidPhysics.LightFade, dt)
                            val size = lastPull
                            var pullMoving = false
                            var stretch = LiquidPhysics.Scale(1f, 1f)
                            if (size != null) {
                                val p = pointerPull?.takeIf { down }
                                val side = maxOf(size.width, size.height)
                                val k = LiquidPhysics.pullTuning(side, p != null)
                                val reach = LiquidPhysics.pullReach(side)
                                val ex = LiquidPhysics.stepSpring(px, LiquidPhysics.rubberBand(p?.dx ?: 0.0, reach), k, dt)
                                val ey = LiquidPhysics.stepSpring(py, LiquidPhysics.rubberBand(p?.dy ?: 0.0, reach), k, dt)
                                pullMoving = ex || ey
                                stretch = LiquidPhysics.pullScale(size.width, size.height, px, py)
                            }
                            frame.value = LiquidFrame(touch, press.x, hoverX.x, hoverY.x, light.x, px.x.toFloat(), py.x.toFloat(), stretch)
                            a || b || c || d || pullMoving
                        }
                    } while (moving)
                }
            }
        }
    }
    return frame
}

/**
 * Put on the visual control, sharing the native input's interaction source. Draw-phase
 * scaling changes neither measurement nor pointer/semantics bounds. The clipped LIGHT
 * is drawn after the optical body but under text and icons. A field keeps its caret,
 * selection and IME untouched. Optional PULL only observes an established press; no drag
 * capture, web popup morph, or backdrop sampling here.
 */
@Composable
internal fun Modifier.liquidControlSurface(
    shape: Shape,
    interactionSource: InteractionSource,
    tint: Color = HoshinoTheme.colors.surface,
    emphasized: Boolean = false,
    enabled: Boolean = true,
    field: Boolean = false,
    underlay: LensUnderlay? = null,
    pull: Boolean = false,
    scoped: Boolean = false,
): Modifier = liquidInteractionChrome(shape, interactionSource, tint, emphasized, enabled, field, ownSurface = true, underlay = underlay, pull = pull, scoped = scoped)

/** A choice is a region of its parent's glass, rather than a second plate in a menu. */
@Composable
internal fun Modifier.liquidChoiceFeedback(
    shape: Shape,
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    stayStill: Boolean = false,
): Modifier = liquidInteractionChrome(
    shape, interactionSource, HoshinoTheme.colors.surface, emphasized = false,
    enabled = enabled, field = stayStill, ownSurface = false,
)

@Composable
private fun Modifier.liquidInteractionChrome(
    shape: Shape,
    interactionSource: InteractionSource,
    tint: Color,
    emphasized: Boolean,
    enabled: Boolean,
    field: Boolean,
    ownSurface: Boolean,
    underlay: LensUnderlay? = null,
    pull: Boolean = false,
    scoped: Boolean = false,
): Modifier {
    if ((!HoshinoTheme.ambientGlass && !scoped) || !enabled) return if (ownSurface) glassSurfaceWithTrack(shape, tint, emphasized, underlay) else clip(shape)
    val c = HoshinoTheme.colors
    val motionScale = HoshinoTheme.motion.durationScale
    val density = LocalDensity.current.density
    val allowPull = pull && !field && motionScale > 0f
    val pullEvents = remember(interactionSource, allowPull) { if (allowPull) MutableStateFlow<LiquidPull?>(null) else null }
    val frame = rememberLiquidFrame(interactionSource, field, motionScale, pullEvents)
    val white = LiquidPhysics.lightStrength(c.bg.luminance())
    val shapeMotion = if (field || motionScale <= 0f) Modifier else Modifier.drawWithContent {
        val visual = frame.value
        if (visual.press == 0.0 && visual.hoverX == 0.0 && visual.hoverY == 0.0 &&
            visual.pullX == 0f && visual.pullY == 0f && visual.stretch == LiquidPhysics.Scale(1f, 1f)) {
            drawContent()
        } else {
            val swelling = LiquidPhysics.lensScale(
                size.width / density, size.height / density,
                visual.press, visual.hoverX, visual.hoverY,
            )
            withTransform({
                translate(visual.pullX * density, visual.pullY * density)
                scale(swelling.x * visual.stretch.x, swelling.y * visual.stretch.y, center)
            }) { this@drawWithContent.drawContent() }
        }
    }
    val body = when {
        scoped && ownSurface -> Modifier.clearLiquidEdge(shape, strength = if (emphasized) 1.15f else .9f)
        ownSurface -> Modifier.glassSurfaceWithTrack(shape, tint, emphasized, underlay)
        else -> Modifier.clip(shape)
    }
    return then(if (pullEvents == null) Modifier else Modifier.observeLiquidPull(pullEvents, density))
        .then(shapeMotion).then(body).drawBehind {
        val f = frame.value
        val strength = f.light.coerceIn(0.0, 1.0).toFloat() * white
        if (strength > 0f) {
            // A ripple position from keyboard activation can be Unspecified: the centre is its origin.
            val at = if (f.touch == Offset.Unspecified) center else Offset(
                f.touch.x.coerceIn(0f, size.width), f.touch.y.coerceIn(0f, size.height),
            )
            val radius = LiquidPhysics.lightRadiusDp(size.maxDimension / density) * density
            drawRect(Brush.radialGradient(
                listOf(Color.White.copy(alpha = strength), Color.Transparent),
                center = at,
                radius = radius,
            ))
        }
    }
}
