package app.hoshino.harness.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import app.hoshino.harness.ui.theme.scopedGlassFace
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

internal data class GlassStaticInk(val layout: TextLayoutResult, val position: Offset, val tone: Color)
private val LocalGlassStaticInk = staticCompositionLocalOf<((Any, GlassStaticInk) -> Unit)?> { null }

private fun Rect.growBox() = MenuGrow.Box(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
internal fun MenuGrow.Box.nativeRect() = Rect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())

/** Opt-in only for static, app-declared action labels. Do not pass user data or view captures. */
@Composable
internal fun GlassFlightStaticLabel(text: String, style: TextStyle, color: Color) {
    val store = LocalGlassStaticInk.current
    if (store == null) {
        Text(text, style = style, color = color)
        return
    }
    val key = remember(text) { Any() }
    val coords = remember { arrayOfNulls<Offset>(1) }
    val textLayout = remember { arrayOfNulls<TextLayoutResult>(1) }
    fun update() {
        val xy = coords[0] ?: return
        val layout = textLayout[0] ?: return
        store(key, GlassStaticInk(layout, xy, color))
    }
    Text(text, Modifier.onGloballyPositioned {
        coords[0] = it.menuScreenRect()?.topLeft
        update()
    }, style = style, color = color, onTextLayout = { textLayout[0] = it; update() })
}

internal val LocalGlassMenuFlight = staticCompositionLocalOf<GlassMenuFlight?> { null }

internal class GlassMenuFlight {
    data class Pose(val owner: Any, val source: Rect, val pane: Rect, val opening: Boolean, val ink: List<GlassStaticInk> = emptyList())
    var pose by mutableStateOf<Pose?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var viewport by mutableStateOf<Rect?>(null)
    var ink by mutableFloatStateOf(0f)
        private set
    private val spring = MenuGrow.Clock()

    // Local Android policy for IME/resize: ease measured endpoint corrections without
    // changing the upstream spring or ordinary fixed-anchor geometry.
    private data class Carry(
        val x: Double, val y: Double, val widthRatio: Double, val heightRatio: Double,
        val radiusFraction: Double,
    )
    private var carry by mutableStateOf<Carry?>(null)
    private var reflowTime by mutableStateOf(0.0)
    var layoutEpoch by mutableIntStateOf(0)
        private set
    val inputReady get() = progress >= .98f && carry == null

    private fun baseShape(s: Pose, density: Float) =
        MenuGrow.frame(s.source.growBox(), s.pane.growBox(), (24f * density).toDouble(), density.toDouble(), progress.toDouble())

    private fun MenuGrow.Frame.halfWidth() = (box.r - box.l) / 2
    private fun MenuGrow.Frame.halfHeight() = (box.b - box.t) / 2
    private fun MenuGrow.Frame.radiusRatio() = radius / min(halfWidth(), halfHeight())

    fun shape(density: Float): MenuGrow.Frame? {
        val s = pose ?: return null
        val current = baseShape(s, density)
        val offset = carry ?: return current
        val amount = 1 - MenuGrow.smooth(0.0, ReflowDuration, reflowTime)
        val b = current.box
        val x = (b.l + b.r) / 2 + offset.x * amount
        val y = (b.t + b.b) / 2 + offset.y * amount
        val hw = max(0.5 * density, current.halfWidth() * exp(kotlin.math.ln(offset.widthRatio) * amount))
        val hh = max(0.5 * density, current.halfHeight() * exp(kotlin.math.ln(offset.heightRatio) * amount))
        val radius = min(hw, hh) * (current.radiusRatio() + offset.radiusFraction * amount).coerceIn(0.0, 1.0)
        return MenuGrow.Frame(MenuGrow.Box(x - hw, y - hh, x + hw, y + hh), radius)
    }

    private fun rebase(before: MenuGrow.Frame?, target: Pose, density: Float) {
        if (before == null) return
        val after = baseShape(target, density)
        val a = before.box
        val b = after.box
        carry = Carry(
            (a.l + a.r - b.l - b.r) / 2, (a.t + a.b - b.t - b.b) / 2,
            before.halfWidth() / after.halfWidth(), before.halfHeight() / after.halfHeight(),
            before.radiusRatio() - after.radiusRatio(),
        )
        reflowTime = 0.0
        layoutEpoch++
    }

    fun open(owner: Any, source: Rect, pane: Rect, density: Float = 1f): Boolean {
        val visible = viewport ?: return false
        if (!visible.overlaps(source) || !visible.overlaps(pane)) {
            remove(owner)
            return false
        }
        val old = pose
        if (old?.owner !== owner) {
            spring.snap(false); progress = 0f; ink = 0f; carry = null
        } else if ((source != old.source || pane != old.pane) && progress > 0f) {
            rebase(shape(density), Pose(owner, source, pane, true), density)
        }
        pose = Pose(owner, source, pane, true)
        return true
    }

    fun close(owner: Any, source: Rect?, ink: List<GlassStaticInk> = emptyList(), density: Float = 1f) {
        val old = pose ?: return
        if (old.owner !== owner) return
        if (source == null || viewport?.overlaps(source) != true) {
            remove(owner)
        } else {
            // Labels received before an intervening native-window move may be stale.
            val stableInk = if (carry != null || source != old.source) emptyList() else ink.take(4)
            val next = old.copy(source = source, opening = false, ink = stableInk)
            if (source != old.source && progress > 0f) rebase(shape(density), next, density)
            pose = next
        }
    }

    fun remove(owner: Any) {
        if (pose?.owner === owner) {
            spring.snap(false)
            progress = 0f; ink = 0f; carry = null
            pose = null
        }
    }

    fun step(dt: Double, scale: Float): Boolean {
        val current = pose ?: return false
        val alive = if (scale > 0f) spring.step(current.opening, dt / scale)
            else { spring.snap(current.opening); false }
        progress = spring.position.toFloat()
        ink = spring.ink.toFloat()
        if (carry != null) {
            reflowTime = if (scale > 0f) reflowTime + dt / scale else ReflowDuration
            if (reflowTime >= ReflowDuration) carry = null
        }
        if (!alive && !current.opening) { carry = null; pose = null }
        return alive || carry != null
    }

    private companion object { const val ReflowDuration = .14 }
}

@Composable
internal fun GlassMenuFlightHost(content: @Composable () -> Unit) {
    val c = HoshinoTheme.colors
    val ambient = HoshinoTheme.ambientGlass
    val localMenus = HoshinoTheme.allowsLiquid(LiquidSurface.ComposerAttachmentMenu) ||
        HoshinoTheme.allowsLiquid(LiquidSurface.MarketSourceMenu)
    val motion = HoshinoTheme.motion.durationScale
    val scale = if (ambient || localMenus) motion else 0f
    val dialogScale = if (ambient) motion else 0f
    val flight = remember { GlassMenuFlight() }
    val dialogExit = remember { GlassDialogExit() }
    val target = flight.pose?.let { it.owner to it.opening }
    LaunchedEffect(target, scale, flight.layoutEpoch) {
        if (target == null) return@LaunchedEffect
        var last: Long? = null
        do {
            val moving = withFrameNanos { now ->
                val dt = (last?.let { (now - it) / 1e9 } ?: 1.0 / 60).coerceIn(0.0, .033)
                last = now
                flight.step(dt, scale)
            }
        } while (moving)
    }
    CompositionLocalProvider(
        LocalGlassMenuFlight provides flight.takeIf { scale > 0f },
        LocalGlassDialogExit provides dialogExit.takeIf { dialogScale > 0f },
    ) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { flight.viewport = it.menuScreenRect() }) {
            content()
            GlassDialogExitLayer(dialogExit, dialogScale) { flight.viewport }
            if (scale > 0f) {
                val dark = c.surface.luminance() < .27f
                val material = remember(c.surface, c.isDark, dark) {
                    LiquidMaterial.create(c.surface.toArgb(), if (dark) 0xff1c1d21.toInt() else 0xffe2e4e9.toInt(),
                        c.isDark, dark, raised = true)
                }
                val clearEdge = remember(c.bg, c.isDark) {
                    LiquidMaterial.create(c.bg.copy(alpha = .74f).toArgb(),
                        if (c.isDark) 0xff424856.toInt() else 0xffccd6e4.toInt(),
                        c.isDark, c.isDark, raised = false)
                }
                // Draw only; dismissing the native popup always releases focus and hit testing.
                val mask = remember { Path() }
                val light = rememberGlassLightReceiver()
                Canvas(Modifier.matchParentSize().then(light.modifier)) {
                    val p = flight.progress
                    val pose = flight.pose ?: return@Canvas
                    val view = flight.viewport ?: return@Canvas
                    if (p <= 0f) return@Canvas
                    val shape = flight.shape(density) ?: return@Canvas
                    val r = shape.box.nativeRect().translate(-view.topLeft)
                    val radius = shape.radius.toFloat()
                    translate(r.left, r.top) {
                        // Compose one transmitting coat over what is already visible.
                        // The narrow glass optical edge contributes zero center cover.
                        if (!ambient) drawRoundRect(scopedGlassFace(c), size = Size(r.width, r.height),
                            cornerRadius = CornerRadius(radius))
                        val profile = if (ambient) material else clearEdge.copy(
                            edgeWidthPx = 6.dp.toPx(), edgeReflectionGain = 1.28f)
                        LiquidLens.draw(drawContext.canvas.nativeCanvas,
                            LensGeometry(r.width, r.height, LensCorners.uniform(radius)), profile, opticalMix = 0f,
                            aim = light.aimAt(r.center.x, r.center.y))
                        if (!ambient) {
                            val stroke = .75.dp.toPx()
                            drawRoundRect(
                                (if (c.isDark) Color.White else Color.Black).copy(alpha = if (c.isDark) .28f else .15f),
                                topLeft = Offset(stroke / 2, stroke / 2),
                                size = Size((r.width - stroke).coerceAtLeast(0f), (r.height - stroke).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius((radius - stroke / 2).coerceAtLeast(0f)),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                            )
                        }
                    }
                    val alpha = if (pose.opening) 0f else flight.ink
                    if (alpha > 0f && pose.ink.isNotEmpty()) {
                        mask.reset()
                        mask.addRoundRect(RoundRect(r, CornerRadius(radius)))
                        clipPath(mask) {
                            for (ink in pose.ink) drawText(
                                ink.layout, color = ink.tone,
                                topLeft = ink.position - view.topLeft, alpha = alpha,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GlassFlightDropdown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    anchor: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    surface: LiquidSurface = LiquidSurface.AmbientChrome,
    menu: @Composable ColumnScope.() -> Unit,
) {
    val availableFlight = LocalGlassMenuFlight.current
    val flight = if (HoshinoTheme.allowsLiquid(surface)) availableFlight else null
    val owner = remember { Any() }
    val density = LocalDensity.current
    val inset = with(density) { 5.dp.toPx() }
    var source by remember { mutableStateOf<Rect?>(null) }
    val scroll = rememberScrollState()
    DisposableEffect(flight, owner) { onDispose { flight?.remove(owner) } }
    Box(modifier) {
        Box(Modifier.onGloballyPositioned { source = it.menuScreenRect(inset) }.then(
            if (flight == null) Modifier else Modifier.graphicsLayer {
                // Upstream grow label leaves as the native shape opens. Keep hit geometry/semantics.
                alpha = if (flight.pose?.owner === owner) (1.0 - MenuGrow.smooth(.02, .3, flight.progress.toDouble())).toFloat() else 1f
            },
        )) { anchor() }
        if (flight == null) HDropdownMenu(expanded, onDismissRequest, scrollState = scroll, content = menu)
        else if (expanded) {
            // Main-thread layout receipts only; not observable so glyph receipt never requests relayout.
            val ink = remember { LinkedHashMap<Any, GlassStaticInk>(4) }
            var pane by remember { mutableStateOf<Rect?>(null) }
            var joined by remember { mutableStateOf(false) }
            var attempted by remember { mutableStateOf(false) }
            LaunchedEffect(pane, source, flight.viewport) {
                val start = source
                val end = pane
                if (start != null && end != null && flight.viewport != null) {
                    joined = flight.open(owner, start, end, density.density)
                    attempted = true
                }
            }
            LaunchedEffect(Unit) { delay(96); attempted = true }
            DisposableEffect(flight, owner) { onDispose { flight.close(owner, source, ink.values.toList(), density.density) } }
            LiquidDropdownPopup(
                onDismissRequest, Modifier, DpOffset.Zero, scroll, PopupProperties(focusable = true),
                cleanChrome = surface != LiquidSurface.AmbientChrome,
                externalProgress = { if (joined) flight.progress.toDouble() else if (!attempted) 0.0 else null },
                measuredFlight = { if (joined) flight else null },
                onVisualBounds = { pane = it },
                content = {
                    CompositionLocalProvider(LocalGlassStaticInk provides { key, label ->
                        if (key in ink || ink.size < 4) ink[key] = label
                    }) { menu() }
                },
            )
        }
    }
}

internal fun LayoutCoordinates.menuScreenRect(inset: Float = 0f): Rect? {
    if (!isAttached || size.width <= 2 * inset || size.height <= 2 * inset) return null
    val a = localToScreen(Offset(inset, inset))
    val b = localToScreen(Offset(size.width - inset, size.height - inset))
    return if (a.x.isFinite() && a.y.isFinite() && b.x.isFinite() && b.y.isFinite() && b.x > a.x && b.y > a.y) Rect(a, b) else null
}
