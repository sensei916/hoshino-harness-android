// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import app.hoshino.harness.appearance.AppearancePreferences
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.appearance.allowsLiquidSurface

internal fun PhoneCapsule.Host.drawsCapsuleGlass() = allowsLiquidSurface(AppearancePreferences.isGlass(appearancePrefs), LiquidSurface.FloatingCapsule)

internal fun PhoneCapsule.Host.px(v: Int) = (v * dp).toInt()

internal fun PhoneCapsule.Host.updateIndicator(color: Int?) = dot.setStatus(color)

internal fun PhoneCapsule.Host.ballLeft() = prefs.getBoolean("left", false)

internal fun PhoneCapsule.Host.ballX(tucked: Boolean) = BallGeometry.windowX(ballLeft(), ctx.resources.displayMetrics.widthPixels, ballD, ballRoom, ballMargin, tucked)
