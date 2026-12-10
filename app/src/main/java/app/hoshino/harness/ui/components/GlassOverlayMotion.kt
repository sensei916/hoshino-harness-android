package app.hoshino.harness.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import app.hoshino.harness.ui.theme.relayGlassWindowLight
import kotlin.math.abs
import kotlin.math.pow

internal val LocalGlassMenuInputReady = staticCompositionLocalOf { true }

/**
 * Liquid Glass UI (MIT), pinned in vendor/liquid-glass/SOURCE.md.
 * engine.ts:833–865 (MENU); glass-popup.tsx:665–689,1064–1068 (grow shape / spring).
 * The popup's native window starts at its final position; only the optic is animated.
 */
internal object GlassMenuMotion {
    val spring = LiquidPhysics.Tuning(2.0 * kotlin.math.PI / 0.94, 1.0 - 0.18)

    data class Placement(val anchor: IntRect, val bounds: IntRect)
    data class Frame(val rect: Rect, val corner: Float)

    fun contentAlpha(p: Double): Float = smooth(0.4, 0.9, p).toFloat()

    fun frame(placement: Placement?, width: Float, height: Float, targetCorner: Float, progress: Double): Frame {
        val final = Rect(0f, 0f, width, height)
        if (progress >= 1.0 || placement == null || width <= 1f || height <= 1f) {
            return Frame(final, targetCorner.coerceAtMost(minOf(width, height) / 2f))
        }
        val p = progress.coerceAtLeast(0.0)
        val a = placement.anchor
        val b = placement.bounds
        val anchorX = (a.left + a.right) / 2f - b.left
        val anchorY = (a.top + a.bottom) / 2f - b.top
        val apartY = b.top >= a.bottom || b.bottom <= a.top
        val apartX = b.left >= a.right || b.right <= a.left
        val alongY = if (apartY == apartX) abs(anchorY / height - 0.5f) >= abs(anchorX / width - 0.5f) else apartY
        // The real trigger is out of reach of this native popup window. Project it into
        // the near edge rather than changing pointer bounds or copying the other window.
        val seedWidth = a.width.toFloat().coerceIn(1f, (width * 0.62f).coerceAtLeast(1f))
        val seedHeight = a.height.toFloat().coerceIn(1f, (height * 0.55f).coerceAtLeast(1f))
        val startX = (anchorX - seedWidth / 2f).coerceIn(0f, width - seedWidth)
        val startY = (anchorY - seedHeight / 2f).coerceIn(0f, height - seedHeight)
        val x = if (alongY) p.pow(1.4) else 1.0 - (1.0 - p).pow(1.6)
        val y = if (alongY) 1.0 - (1.0 - p).pow(1.6) else p.pow(1.4)
        val rect = Rect(
            mix(startX, 0f, x), mix(startY, 0f, y),
            mix(startX + seedWidth, width, x), mix(startY + seedHeight, height, y),
        )
        val half = minOf(rect.width, rect.height) / 2f
        val own = mix(minOf(seedWidth, seedHeight) / 2f, targetCorner.coerceAtMost(half), p)
        val rounded = maxOf(own, 2f * 0.34f * half).coerceAtMost(half)
        val corner = mix(own, rounded, 1.0 - smooth(0.35, 0.8, p)).coerceIn(0f, half)
        return Frame(rect, corner)
    }

    private fun mix(a: Float, b: Float, p: Double) = a + (b - a) * p.toFloat()

    private fun smooth(a: Double, b: Double, p: Double): Double {
        val t = ((p - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
}

/** Placement preference compatible with a standard vertical Android dropdown; no framework internals. */
internal fun glassMenuPosition(
    anchor: IntRect,
    window: IntSize,
    popup: IntSize,
    offset: IntOffset,
    verticalMargin: Int,
    direction: LayoutDirection,
): IntOffset {
    val maxX = (window.width - popup.width).coerceAtLeast(0)
    val maxY = (window.height - popup.height).coerceAtLeast(0)
    val start = anchor.left + offset.x
    val end = anchor.right - popup.width - offset.x
    val xPreferred = if (direction == LayoutDirection.Ltr) start else end
    val xOther = if (direction == LayoutDirection.Ltr) end else start
    val x = when {
        xPreferred in 0..maxX -> xPreferred
        xOther in 0..maxX -> xOther
        direction == LayoutDirection.Ltr -> if (anchor.left >= 0) maxX else 0
        else -> if (anchor.right <= window.width) 0 else maxX
    }
    val margin = verticalMargin.coerceIn(0, maxY / 2)
    val below = maxOf(anchor.bottom + offset.y, margin)
    val above = anchor.top - popup.height - offset.y
    val centered = anchor.top - popup.height / 2
    val allowed = margin..(maxY - margin)
    val y = when {
        below in allowed -> below
        above in allowed -> above
        centered in allowed -> centered
        else -> maxY - margin
    }
    return IntOffset(x, y)
}

@Composable
internal fun LiquidDropdownPopup(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    offset: DpOffset,
    scrollState: ScrollState,
    properties: PopupProperties,
    cleanChrome: Boolean = false,
    externalProgress: (() -> Double?)? = null,
    measuredFlight: (() -> GlassMenuFlight?)? = null,
    onVisualBounds: ((Rect?) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val motionScale = HoshinoTheme.motion.durationScale
    val placement = remember { mutableStateOf<GlassMenuMotion.Placement?>(null) }
    val ready = remember { mutableStateOf(false) }
    val progress = remember { mutableDoubleStateOf(if (motionScale <= 0f) 1.0 else 0.0) }
    val positioned = ready.value
    val live = rememberUpdatedState(externalProgress)
    val measured = rememberUpdatedState(measuredFlight)
    val bounds = rememberUpdatedState(onVisualBounds)
    val position = remember(offset, density) {
        val shifted = with(density) { IntOffset(offset.x.roundToPx(), offset.y.roundToPx()) }
        val margin = with(density) { 48.dp.roundToPx() }
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val at = glassMenuPosition(anchorBounds, windowSize, popupContentSize, shifted, margin, layoutDirection)
                if (popupContentSize.width > 0 && popupContentSize.height > 0) {
                    placement.value = GlassMenuMotion.Placement(
                        anchorBounds,
                        IntRect(at.x, at.y, at.x + popupContentSize.width, at.y + popupContentSize.height),
                    )
                    ready.value = true
                }
                return at
            }
        }
    }
    LaunchedEffect(positioned, motionScale) {
        if (motionScale <= 0f) {
            progress.doubleValue = 1.0
            return@LaunchedEffect
        }
        if (!positioned || progress.doubleValue == 1.0) return@LaunchedEffect
        val spring = LiquidPhysics.Spring(x = progress.doubleValue)
        var previous: Long? = null
        do {
            val moving = withFrameNanos { now ->
                val dt = (previous?.let { (now - it) / 1_000_000_000.0 } ?: (1.0 / 60))
                    .coerceIn(0.0, 1.0 / 30) / motionScale
                previous = now
                val active = LiquidPhysics.stepSpring(spring, 1.0, GlassMenuMotion.spring, dt)
                progress.doubleValue = spring.x.coerceAtMost(1.0)
                active
            }
        } while (moving)
    }
    // Keep Modal focus, Escape/back and outside dismissal in Android's Popup. Closing
    // intentionally dismisses immediately so no invisible/retiring popup steals a tap.
    Popup(popupPositionProvider = position, onDismissRequest = onDismissRequest, properties = properties) {
        Box(
            modifier
                .width(IntrinsicSize.Max)
                .relayGlassWindowLight()
                .then(if (onVisualBounds != null) Modifier.onGloballyPositioned {
                    bounds.value?.invoke(it.menuScreenRect())
                } else Modifier)
                .then(if (externalProgress != null) Modifier.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if ((measured.value?.invoke()?.inputReady ?: (live.value?.invoke()?.let { it >= .98 } ?: true)).not()) event.changes.forEach { it.consume() }
                        }
                    }
                } else Modifier)
                .liquidMenuPane(placement, progress, { live.value?.invoke() }, { measured.value?.invoke() }, cleanChrome)
                .semantics { paneTitle = "操作菜单" },
        ) {
            val interactive = remember { derivedStateOf { measured.value?.invoke()?.inputReady ?: (live.value?.invoke()?.let { it >= .98 } ?: true) } }
            CompositionLocalProvider(LocalGlassMenuInputReady provides interactive.value) {
                Column(
                    Modifier.graphicsLayer {
                        val external = live.value?.invoke()
                        val flight = measured.value?.invoke()
                        alpha = flight?.ink ?: GlassMenuMotion.contentAlpha(
                            if (external == null) progress.doubleValue else ((external - .79) / .21).coerceIn(0.0, 1.0))
                        // glass-popup.tsx 140–146, 777–785: optional soft focus when content arrives.
                        val blur = if (flight != null && alpha > 0f && alpha < 1f) 6.dp.toPx() * (1f - alpha) else 0f
                        renderEffect = if (android.os.Build.VERSION.SDK_INT >= 31 && blur >= 2f) BlurEffect(blur, blur, TileMode.Decal) else null
                        compositingStrategy = if (renderEffect != null) CompositingStrategy.Offscreen else CompositingStrategy.ModulateAlpha
                    }.padding(vertical = 8.dp).verticalScroll(scrollState),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun Modifier.liquidMenuPane(
    placement: State<GlassMenuMotion.Placement?>,
    progress: State<Double>,
    externalProgress: () -> Double? = { null },
    measured: () -> GlassMenuFlight? = { null },
    cleanChrome: Boolean = false,
): Modifier {
    val colors = HoshinoTheme.colors
    val face = if (cleanChrome) colors.bg else colors.surface
    val dark = face.luminance() < 0.27f
    val edge = if (dark) Color(0xFF1C1D21) else Color(0xFFE2E4E9)
    val material = LiquidMaterial.create(face.toArgb(), edge.toArgb(), colors.isDark, dark, raised = true)
    val shape = HoshinoShapes.card
    val light = rememberGlassLightReceiver()
    return then(light.modifier).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val corner = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
        val path = Path()
        onDrawWithContent {
            val p = externalProgress()
            val flight = measured()
            if (flight != null) {
                // The activity draws the one complete geometry, even outside the popup bounds.
                // This native window supplies only live content through that same screen-space mask.
                val pane = flight.pose?.pane ?: return@onDrawWithContent
                val shapeNow = flight.shape(density) ?: return@onDrawWithContent
                val local = shapeNow.box.nativeRect().translate(-pane.topLeft)
                if (flight.ink > 0f && local.width > 0f && local.height > 0f) {
                    path.reset()
                    path.addRoundRect(RoundRect(local, CornerRadius(shapeNow.radius.toFloat())))
                    clipPath(path) { this@onDrawWithContent.drawContent() }
                }
                return@onDrawWithContent
            }
            if (p != null && p < .995) {
                drawContent()
                return@onDrawWithContent
            }
            val frame = GlassMenuMotion.frame(placement.value, size.width, size.height, corner, if (p == null) progress.value else 1.0)
            val box = frame.rect
            if (box.width > 0f && box.height > 0f) {
                translate(box.left, box.top) {
                    if (cleanChrome) drawRoundRect(app.hoshino.harness.ui.theme.scopedGlassFace(colors),
                        size = androidx.compose.ui.geometry.Size(box.width, box.height),
                        cornerRadius = CornerRadius(frame.corner))
                    val profile = if (cleanChrome) material.copy(edgeWidthPx = 6.dp.toPx(), edgeReflectionGain = 1.24f) else material
                    LiquidLens.draw(
                        drawContext.canvas.nativeCanvas,
                        LensGeometry(box.width, box.height, LensCorners.uniform(frame.corner)),
                        profile,
                        aim = light.aimAt(box.center.x, box.center.y),
                    )
                }
                // Draw-only clipping: layout, keyboard navigation, semantics and hit targets
                // already occupy the final native popup coordinates.
                path.reset()
                path.addRoundRect(RoundRect(box, CornerRadius(frame.corner)))
                clipPath(path) { this@onDrawWithContent.drawContent() }
            }
        }
    }
}
