// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.content.SharedPreferences
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager

internal fun PhoneCapsule.Host.buildCardParams() = overlayParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
    gravity = Gravity.TOP or Gravity.START
    // 点卡片外（可触摸区以外）会收到 ACTION_OUTSIDE → 收起；NOT_TOUCH_MODAL：可聚焦打字时外面的触摸也不被拦下。
    flags = flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
}

internal fun PhoneCapsule.Host.buildAppearanceListener() = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
    val selected = drawsCapsuleGlass()
    floatingGlass.enabled = selected
    dot.invalidate()
    shell.invalidate()
}
