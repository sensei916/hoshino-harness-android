// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.Gravity
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.appearance.nativeGlassMotion

internal fun PhoneCapsule.Host.buildFloatingGlass() = CapsuleGlass(drawsCapsuleGlass()) {
    nativeGlassMotion(appearancePrefs) && android.animation.ValueAnimator.areAnimatorsEnabled()
}

/** m2.21：卡片配色跟随 Hoshino 的主题设置（跟随系统 / 浅 / 深）与动效强度。 */

internal fun PhoneCapsule.Host.buildSt(): CapsuleStyle = run {
    val ui = appearancePrefs
    val night = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    val dark = when (ui.getString("theme", "System")) { "Dark" -> true; "Light" -> false; else -> night }
    // 系统「移除动画」（动画时长缩放 = 0）时一律按「关闭」处理，与应用内一致。
    val systemOff = runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    CapsuleStyle.of(dark, if (systemOff) "off" else ui.getString("motion", "standard"))
}

internal fun PhoneCapsule.Host.buildDotParams() = overlayParams(ballWin, ballWin).apply {
    gravity = Gravity.TOP or Gravity.START
    val dm = ctx.resources.displayMetrics
    x = BallGeometry.windowX(prefs.getBoolean("left", false), dm.widthPixels, ballD, ballRoom, ballMargin, false)
    y = (prefs.getFloat("yRatio", 0.35f) * dm.heightPixels).toInt().coerceIn(0, (dm.heightPixels - ballWin).coerceAtLeast(0))
}
