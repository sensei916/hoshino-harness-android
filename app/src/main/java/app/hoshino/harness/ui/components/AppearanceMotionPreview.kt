package app.hoshino.harness.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import kotlin.math.min

/** Both directions share the same geometry. No projection into a separate popup. */
internal fun anchoredPreviewBounds(anchor: Rect, width: Float, height: Float, travel: Float): Rect {
    val t = travel.coerceIn(0f, 1f)
    if (t == 0f) return anchor
    if (t == 1f) return Rect(0f, 0f, width, height)
    fun mix(a: Float, b: Float) = a + (b - a) * t
    return Rect(mix(anchor.left, 0f), mix(anchor.top, 0f), mix(anchor.right, width), mix(anchor.bottom, height))
}

@Composable
internal fun AppearanceMotionPreview(modifier: Modifier = Modifier) {
    val color = HoshinoTheme.colors
    val type = HoshinoTheme.type
    val motion = HoshinoTheme.motion
    val sim = remember { UpstreamLiquidSpring(0.0) }
    var p by remember { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf(0) }
    var shown by remember { mutableStateOf(false) }
    var parent by remember { mutableStateOf(Offset.Zero) }
    val anchors = remember { mutableStateMapOf<Int, Rect>() }
    val labels = listOf("按一下", "试试", "回弹")
    val icons = listOf(HIcons.Sparkle, HIcons.Palette, HIcons.Bolt)

    // Keep position *and velocity* across a retarget. Back can reverse an opening
    // flight, and a new press on the same card reverses the return without jumping.
    LaunchedEffect(shown, motion) {
        val goal = if (shown) 1.0 else 0.0
        if (!motion.enabled) {
            sim.snap(goal)
            p = goal.toFloat()
            return@LaunchedEffect
        }
        if (sim.x == goal && sim.velocity == 0.0) return@LaunchedEffect
        var prev: Long? = null
        do {
            val running = withFrameNanos { time ->
                val dt = (prev?.let { (time - it) / 1e9 } ?: 1.0 / 60).coerceIn(0.0, .033)
                prev = time
                val changing = sim.step(goal, 18.0 / motion.durationScale, .91, dt)
                p = sim.x.toFloat().coerceIn(0f, 1f)
                changing
            }
        } while (running)
    }
    BackHandler(enabled = shown) { shown = false }

    Box(modifier.fillMaxWidth().height(104.dp).onGloballyPositioned { parent = it.positionInRoot() }) {
        Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            labels.forEachIndexed { index, label ->
                HCard(
                    Modifier.weight(1f).height(104.dp).onGloballyPositioned {
                        val xy = it.positionInRoot()
                        anchors[index] = Rect(xy.x, xy.y, xy.x + it.size.width, xy.y + it.size.height)
                    },
                    onClick = if (!shown && (p < .005f || active == index)) {
                        { active = index; shown = true }
                    } else null,
                    contentPadding = PaddingValues(12.dp),
                ) {
                    HIcon(icons[index], size = 23.dp)
                    Spacer(Modifier.height(9.dp))
                    Text(label, color = color.text, style = type.caption, maxLines = 1)
                }
            }
        }

        val source = anchors[active]?.translate(-parent)
        if (source != null && (shown || p > .001f)) {
            val tint = color.surface
            val dark = tint.luminance() < .27f
            val material = remember(tint, color.isDark, dark) {
                LiquidMaterial.create(tint.toArgb(), if (dark) 0xff1c1d21.toInt() else 0xffe2e4e9.toInt(),
                    color.isDark, dark, raised = true)
            }
            val light = rememberGlassLightReceiver()
            Box(Modifier.matchParentSize().then(light.modifier).drawWithCache {
                val cell = 24.dp.toPx()
                val clip = Path()
                onDrawWithContent {
                    val progress = p
                    val frame = anchoredPreviewBounds(source, size.width, size.height, progress)
                    if (frame.width > 0f && frame.height > 0f && progress > 0f) {
                        val radius = min(min(frame.width, frame.height) * .5f, cell)
                        translate(frame.left, frame.top) {
                            LiquidLens.draw(drawContext.canvas.nativeCanvas,
                                LensGeometry(frame.width, frame.height, LensCorners.uniform(radius)),
                                material, opticalMix = 0f,
                                aim = light.aimAt(frame.center.x, frame.center.y))
                        }
                        clip.reset()
                        clip.addRoundRect(RoundRect(frame, CornerRadius(radius)))
                        clipPath(clip) { this@onDrawWithContent.drawContent() }
                    }
                }
            }) {
                if (shown || p > .48f) {
                    Row(
                        Modifier.align(Alignment.Center).fillMaxWidth().padding(start = 15.dp, end = 9.dp)
                            .graphicsLayer {
                                val t = ((p - .43f) / .47f).coerceIn(0f, 1f)
                                alpha = t * t * (3f - 2f * t)
                                translationX = (source.center.x - size.width / 2f) * (1f - p) * .23f
                            }.semantics { paneTitle = "动效预览" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        HIcon(icons[active], Modifier.size(28.dp), color.accent, size = 28.dp)
                        Column(Modifier.weight(1f)) {
                            Text("从这里展开", color = color.text, style = type.caption, maxLines = 1)
                            Spacer(Modifier.height(4.dp))
                            Text("关闭后回到这张卡片", color = color.text2, style = type.footnote, maxLines = 1)
                        }
                        if (shown && p >= .63f) IconBtn(HIcons.Close, "关闭动效预览", { shown = false })
                        else Spacer(Modifier.size(48.dp))
                    }
                }
            }
        }
    }
}
