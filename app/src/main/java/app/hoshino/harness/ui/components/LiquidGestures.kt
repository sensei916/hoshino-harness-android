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
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.hoshino.harness.appearance.LensUnderlay
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.clearLiquidEdge
import app.hoshino.harness.ui.theme.glassSurfaceWithTrack
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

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
