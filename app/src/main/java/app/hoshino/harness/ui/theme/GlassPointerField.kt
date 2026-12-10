package app.hoshino.harness.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.GlassAim
import kotlin.math.sqrt

/**
 * One passive pointer observer for each glass Compose host. It never consumes input,
 * reads view pixels, or captures text. Source: glass/runtime.ts aimLight and tick.
 * On Android, a finger leaving contact fades like a cursor leaving the browser window.
 */
internal class GlassPointerField {
    var position by mutableStateOf(Offset.Zero)
    var active by mutableStateOf(false)
    var mix by mutableFloatStateOf(0f)
    // Popup and activity have different input roots; a dismissed popup must not end
    // a faster subsequent press in the activity. Access is confined to the UI thread.
    private var owner: Any? = null

    fun observe(observer: Any, xy: Offset?, isActive: Boolean) {
        if (isActive) owner = observer
        if (owner !== observer) return
        if (xy != null && xy != Offset.Unspecified && xy.x.isFinite() && xy.y.isFinite()) position = xy
        active = isActive
        if (!isActive) owner = null
    }
}

private val LocalGlassField = staticCompositionLocalOf<GlassPointerField?> { null }

@Composable
internal fun GlassPointerHost(content: @Composable () -> Unit) {
    val field = remember { GlassPointerField() }
    val active = field.active
    LaunchedEffect(active) {
        var last = -1L
        val target = if (active) 1f else 0f
        while (field.mix != target) {
            withFrameNanos { now ->
                val dt = if (last < 0L) 1f / 60f else (now - last) / 1_000_000_000f
                last = now
                field.mix = GlassAim.advance(field.mix, active, dt)
            }
        }
    }
    CompositionLocalProvider(LocalGlassField provides field) {
        Box(Modifier.observeGlassWindow(field), propagateMinConstraints = true) { content() }
    }
}

@Composable
internal fun Modifier.relayGlassWindowLight(): Modifier {
    val field = LocalGlassField.current ?: return this
    return observeGlassWindow(field)
}

@Composable
private fun Modifier.observeGlassWindow(field: GlassPointerField): Modifier {
    val origin = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val owner = remember(field) { Any() }
    return onGloballyPositioned { origin[0] = it }.pointerInput(field, owner) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val c = event.changes.firstOrNull { it.pressed } ?: event.changes.firstOrNull() ?: continue
                    val active = c.pressed || (c.type == PointerType.Mouse && event.type != PointerEventType.Exit)
                    val xy = origin[0]?.takeIf { it.isAttached }?.localToScreen(c.position)
                    field.observe(owner, xy, active)
                }
            }
        } finally { field.observe(owner, null, false) }
    }
}

internal class GlassLightReceiver(
    private val field: GlassPointerField?,
    private val fullReach: Float,
    private val outerReach: Float,
) {
    private data class Placement(val coords: LayoutCoordinates, val origin: Offset, val size: IntSize)
    private data class Sample(val x: Float, val y: Float, val aim: State<GlassAim>)
    private var placement by mutableStateOf<Placement?>(null)
    private var sample: Sample? = null
    val modifier = if (field == null) Modifier else Modifier.onGloballyPositioned {
        placement = Placement(it, it.localToScreen(Offset.Zero), it.size)
    }

    /** Keep the exact studio light under the pointer; nearby edges fall back smoothly.
     * A fixed rest value prevents a distant control depending on every global fade tick.
     * This is Android input routing, not a change to the pinned material itself.
     */
    fun aimAt(x: Float, y: Float): GlassAim {
        if (field == null) return GlassAim.Rest
        val old = sample
        if (old != null && old.x == x && old.y == y) return old.aim.value
        val state = derivedStateOf(structuralEqualityPolicy()) { calculate(x, y) }
        sample = Sample(x, y, state)
        return state.value
    }

    private fun calculate(x: Float, y: Float): GlassAim {
        val mix = field?.mix ?: return GlassAim.Rest
        if (mix <= 0f) return GlassAim.Rest
        val p = placement ?: return GlassAim.Rest
        if (!p.coords.isAttached) return GlassAim.Rest
        // Coordinate conversion handles translated, resized, and right-to-left parents.
        val here = p.coords.screenToLocal(field.position)
        if (here == Offset.Unspecified || !here.x.isFinite() || !here.y.isFinite()) return GlassAim.Rest
        val dx = maxOf(0f, -here.x, here.x - p.size.width)
        val dy = maxOf(0f, -here.y, here.y - p.size.height)
        val d2 = dx * dx + dy * dy
        if (d2 >= outerReach * outerReach) return GlassAim.Rest
        val t = if (d2 <= fullReach * fullReach) 0f else
            ((sqrt(d2) - fullReach) / (outerReach - fullReach)).coerceIn(0f, 1f)
        val exposure = mix * (1f - t * t * (3f - 2f * t))
        return GlassAim.from(here.x - x, here.y - y, exposure)
    }
}

@Composable
internal fun rememberGlassLightReceiver(enabled: Boolean = true): GlassLightReceiver {
    val field = LocalGlassField.current.takeIf { enabled }
    val density = LocalDensity.current
    return remember(field, density) {
        with(density) { GlassLightReceiver(field, fullReach = 24.dp.toPx(), outerReach = 120.dp.toPx()) }
    }
}
