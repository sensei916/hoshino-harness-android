package app.hoshino.harness.appearance

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.TextView

/** App-owned legacy surfaces that can't use composition locals (windowed assistant, MCP preview). */
internal class NativeViewGlass private constructor(private val context: Context, private val dark: Boolean) {
    companion object {
        fun from(context: Context): NativeViewGlass? {
            val prefs = context.getSharedPreferences(AppearancePreferences.STORE, Context.MODE_PRIVATE)
            if (!allowsLiquidSurface(AppearancePreferences.isGlass(prefs), LiquidSurface.AmbientChrome)) return null
            val dark = when (prefs.all[AppearancePreferences.BRIGHTNESS_KEY]) {
                "Light" -> false
                "Dark", "Oled" -> true
                else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
            }
            return NativeViewGlass(context, dark)
        }
    }
    val body = if (dark) 0xFFF0F5FF.toInt() else 0xFF14213A.toInt()
    val secondaryText = if (dark) 0xFFBBCBE7.toInt() else 0xFF415671.toInt()
    private fun dp(n: Float) = context.resources.displayMetrics.density * n
    private val appearance = context.getSharedPreferences(AppearancePreferences.STORE, Context.MODE_PRIVATE)
    private fun pane(panel: Boolean, light: GlassNativeLight): Drawable = object : Drawable() {
        private val radius = dp(if (panel) 18f else 22f)
        private val material = LiquidMaterial.create(
            if (dark) 0xFF161616.toInt() else 0xFFF5F5F5.toInt(),
            if (dark) 0xFFD9DDE1.toInt() else 0xFFFFFFFF.toInt(),
            pageDark = dark, darkFace = dark, raised = panel,
        )
        private var opacity = 255
        override fun draw(canvas: Canvas) {
            val save = if (opacity < 255) canvas.saveLayerAlpha(bounds.left.toFloat(), bounds.top.toFloat(),
                bounds.right.toFloat(), bounds.bottom.toFloat(), opacity) else canvas.save()
            try {
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                LiquidLens.draw(canvas,
                    LensGeometry(bounds.width().toFloat(), bounds.height().toFloat(), LensCorners.uniform(radius)),
                    material, aim = light.aim)
            } finally { canvas.restoreToCount(save) }
        }
        override fun setAlpha(alpha: Int) { opacity = alpha.coerceIn(0, 255); invalidateSelf() }
        override fun getAlpha(): Int = opacity
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        override fun getOutline(outline: Outline) { outline.setRoundRect(bounds, radius) }
        @Suppress("DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
    fun panel(view: View) {
        val pad = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        val light = GlassNativeLight()
        view.background = GlassHotspotBackground(pane(true, light), light) { nativeGlassMotion(appearance) }
        view.setPadding(pad[0], pad[1], pad[2], pad[3])
    }
    fun control(view: TextView) {
        val pad = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
        view.backgroundTintList = null
        val light = GlassNativeLight()
        val ripple = RippleDrawable(ColorStateList.valueOf(if (dark) 0x4489BAFF else 0x2D3566B1),
            pane(false, light), null)
        view.background = GlassHotspotBackground(ripple, light) { nativeGlassMotion(appearance) }
        view.setPadding(pad[0], pad[1], pad[2], pad[3])
        view.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(secondaryText, body),
        ))
        view.setHintTextColor(secondaryText)
    }
}
