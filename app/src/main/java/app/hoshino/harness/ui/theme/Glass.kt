package app.hoshino.harness.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import app.hoshino.harness.appearance.AppearancePreferences
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LensUnderlay
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.appearance.LiquidSurface

/** Material choice only. Brightness, OLED and typography are separate preferences. */
enum class ThemeStyle(val storageKey: String) {
    Original("original"),
    Glass(AppearancePreferences.GLASS);

    companion object {
        fun parse(key: String?): ThemeStyle =
            entries.firstOrNull { it.storageKey == key } ?: Original
    }
}

internal val LocalThemeStyle = staticCompositionLocalOf { ThemeStyle.Original }

/** A material selection may set the page polarity, never a fog layer or reading palette. */
internal fun glassPalette(base: HoshinoColors): HoshinoColors =
    base.copy(bg = if (base.isDark) Color.Black else Color.White)

@Composable
fun Modifier.hoshinoBackdrop(): Modifier = background(HoshinoTheme.colors.bg)

/** One neutral, translucent face. At most 64% cover, including over inverse tones. */
internal fun scopedGlassFace(c: HoshinoColors): Color =
    c.bg.copy(alpha = if (c.isDark) .64f else .61f)

/**
 * One bounded edge, never a fill: the upstream bevel samples the authored local
 * rim field. The center has zero optical alpha, and children/text draw above it.
 */
@Composable
internal fun Modifier.clearLiquidEdge(shape: Shape, focused: Boolean = false, strength: Float = 1f): Modifier {
    val c = HoshinoTheme.colors
    val reflection = strength.coerceIn(0.5f, 1.15f)
    val hairline = when {
        focused -> c.accent.copy(alpha = .68f)
        c.isDark -> Color.White.copy(alpha = .30f * reflection)
        else -> Color.Black.copy(alpha = .27f * reflection)
    }
    return clip(shape).drawWithCache {
        val g = LensGeometry(size.width, size.height, shape.createOutline(size, layoutDirection, this).lensCorners())
        val localFace = c.bg.copy(alpha = if (c.isDark) .73f else .65f)
        val localRim = if (c.isDark) 0xFF4C505A.toInt() else 0xFFD3D6DD.toInt()
        val m = LiquidMaterial.create(localFace.toArgb(), localRim, c.isDark, c.isDark, false)
            .copy(edgeWidthPx = 8f * density, edgeReflectionGain = 1f + .28f * reflection)
        onDrawBehind {
            LiquidLens.draw(drawContext.canvas.nativeCanvas, g, m)
        }
    }.border(Dp.Hairline, hairline, shape)
}

/** Opt in the physical outline of one control, never the surrounding subtree or an external backdrop. */
@Composable
internal fun Modifier.chromeGlass(
    surface: LiquidSurface,
    shape: Shape,
    original: Modifier = Modifier,
    strength: Float = 1f,
): Modifier = if (HoshinoTheme.allowsLiquid(surface) && HoshinoTheme.motion.enabled) {
    clearLiquidEdge(shape, strength = strength)
} else then(original)

/**
 * Native lens optics based on the upstream material. Both renderers operate on a
 * local procedural material field; they do not capture or blur neighboring views.
 */
@Composable
fun Modifier.glassSurface(
    shape: Shape,
    tint: Color = HoshinoTheme.colors.surface,
    emphasized: Boolean = false,
): Modifier = glassSurfaceWithTrack(shape, tint, emphasized, underlay = null)

@Composable
internal fun Modifier.glassSurfaceWithTrack(
    shape: Shape,
    tint: Color,
    emphasized: Boolean,
    underlay: LensUnderlay?,
): Modifier = glassLens(shape, tint, emphasized, underlay, opticalMix = null)

/** Draw-only clear/frost travel: 0 is exactly the settled material, 1 the clear moving lens. */
@Composable
internal fun Modifier.glassTravelSurface(
    shape: Shape,
    tint: Color = HoshinoTheme.colors.surface,
    emphasized: Boolean = false,
    underlay: LensUnderlay? = null,
    opticalMix: () -> Float,
): Modifier = glassLens(shape, tint, emphasized, underlay, opticalMix)

@Composable
private fun Modifier.glassLens(
    shape: Shape,
    tint: Color,
    emphasized: Boolean,
    underlay: LensUnderlay?,
    opticalMix: (() -> Float)?,
): Modifier {
    val c = HoshinoTheme.colors
    val tone = if (tint.isSpecified) tint else c.surface
    if (!HoshinoTheme.ambientGlass) return clip(shape).background(tone)
    val face = lerp(c.surface, tone.copy(alpha = 1f), tone.alpha)
    val darkFace = face.luminance() < .27f
    val edge = if (darkFace) Color(0xFF1C1D21) else Color(0xFFE2E4E9)
    val material = LiquidMaterial.create(face.toArgb(), edge.toArgb(), c.isDark, darkFace, emphasized, underlay,
        translucentTint = tone.alpha in .01f..0.45f)
    val motion = HoshinoTheme.motion.enabled
    val light = rememberGlassLightReceiver()
    return then(light.modifier).clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val geometry = LensGeometry(size.width, size.height, outline.lensCorners())
        onDrawBehind {
            val progress = if (motion) opticalMix?.invoke() ?: 0f else 0f
            LiquidLens.draw(drawContext.canvas.nativeCanvas, geometry, material, opticalMix = progress, aim = light.aimAt(center.x, center.y))
        }
    }
}

private fun Outline.lensCorners(): LensCorners = if (this is Outline.Rounded) {
    val r = roundRect
    LensCorners(
        minOf(r.topLeftCornerRadius.x, r.topLeftCornerRadius.y),
        minOf(r.topRightCornerRadius.x, r.topRightCornerRadius.y),
        minOf(r.bottomRightCornerRadius.x, r.bottomRightCornerRadius.y),
        minOf(r.bottomLeftCornerRadius.x, r.bottomLeftCornerRadius.y),
    )
} else {
    LensCorners.uniform(0f)
}
