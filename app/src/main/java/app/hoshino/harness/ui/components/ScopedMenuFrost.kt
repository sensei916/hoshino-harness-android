package app.hoshino.harness.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HoshinoTheme

/**
 * Only the caller-owned public catalogue rows may be passed here, not a screen
 * or window texture. Re-record only while its own, measured menu covers them.
 * The sharp subtree stays drawn as usual outside the moving rounded mask.
 */
@Composable
internal fun Modifier.publicMarketMenuFrost(visible: Boolean): Modifier {
    val flight = LocalGlassMenuFlight.current
    if (!visible || flight == null || Build.VERSION.SDK_INT < 31 || !HoshinoTheme.motion.enabled) return this
    val activity = LocalContext.current.findFrostActivity() ?: return this
    val layer = rememberGraphicsLayer()
    val bounds = remember { arrayOfNulls<Rect>(1) }
    return onGloballyPositioned { bounds[0] = it.menuScreenRect() }.drawWithCache {
        val path = Path()
        val sigma = 5.5.dp.toPx()
        val effect = if (Build.VERSION.SDK_INT >= 33) runCatching { UpstreamMenuFrost(sigma, size.width, size.height) }.getOrNull() else null
        val fallback = BlurEffect(sigma, sigma, TileMode.Clamp)
        onDrawWithContent {
            drawContent()
            if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
                !drawContext.canvas.nativeCanvas.isHardwareAccelerated) return@onDrawWithContent
            val scene = bounds[0] ?: return@onDrawWithContent
            val glass = flight.shape(density) ?: return@onDrawWithContent
            val r = glass.box.nativeRect().translate(-scene.topLeft)
            if (r.right <= 0f || r.bottom <= 0f || r.left >= size.width || r.top >= size.height || r.isEmpty) return@onDrawWithContent
            path.reset()
            path.addRoundRect(RoundRect(r, CornerRadius(glass.radius.toFloat())))
            // Record below the foreground but no search field, live screen, chat or credentials.
            layer.record { this@onDrawWithContent.drawContent() }
            layer.renderEffect = effect?.forRect(r) ?: fallback
            clipPath(path) { drawLayer(layer) }
        }
    }
}

private tailrec fun Context.findFrostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext !== this) baseContext.findFrostActivity() else null
    else -> null
}

/** Coordinate/sampler adaptation of bilalgursen/liquid-glass engine.ts 'frosted', MIT. */
@RequiresApi(33)
internal class UpstreamMenuFrost(sigma: Float, width: Float, height: Float) {
    internal val shader = RuntimeShader(Spiral)
    private var previous: Rect? = null
    private var effect: androidx.compose.ui.graphics.RenderEffect? = null

    init {
        shader.setFloatUniform("sigma", sigma.coerceAtLeast(1f))
        shader.setFloatUniform("uSize", width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        shader.setFloatUniform("uBox", 0f, 0f, width, height)
    }

    fun forRect(r: Rect): androidx.compose.ui.graphics.RenderEffect {
        if (previous != r || effect == null) {
            shader.setFloatUniform("uBox", r.left, r.top, r.right, r.bottom)
            effect = RenderEffect.createRuntimeShaderEffect(shader, "backdrop").asComposeRenderEffect()
            previous = r
        }
        return checkNotNull(effect)
    }

    private companion object {
        // The pinned engine's r, golden angle and normalized Gaussian weights are unchanged.
        // This local RenderNode input does not have the browser texture's mip levels.
        const val Spiral = """
uniform shader backdrop;
uniform float sigma;
uniform float2 uSize;
uniform float4 uBox;
half4 main(float2 p) {
  if (p.x < uBox.x || p.x > uBox.z || p.y < uBox.y || p.y > uBox.w) return backdrop.eval(p);
  float4 sum = float4(0.0);
  float total = 0.0;
  for (int i = 0; i < 32; i++) {
    float f = float(i) + 0.5;
    float r = sqrt(f / 32.0) * 2.5 * sigma;
    float a = f * 2.39996323;
    float w = exp(-0.5 * r * r / (sigma * sigma));
    float2 q = clamp(p + r * float2(cos(a), sin(a)), float2(0.5), max(float2(0.5), uSize - 0.5));
    sum += float4(backdrop.eval(q)) * w;
    total += w;
  }
  return half4(sum / total);
}
"""
    }
}
