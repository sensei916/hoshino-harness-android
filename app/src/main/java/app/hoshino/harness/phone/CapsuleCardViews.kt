// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hoshino.harness.phone.CapsuleMetrics.CHIP_DP

/** 中间区：对话 / 画面二选一，吃掉卡片里剩下的所有高度（卡片缩放时只有它变）。 */

internal fun PhoneCapsule.Host.buildMiddle() = FrameLayout(ctx).apply {
    addView(chatScroll, FrameLayout.LayoutParams(-1, -1))
    addView(previewArea, FrameLayout.LayoutParams(-1, -1).apply { topMargin = px(2) })
    addView(mcpPane, FrameLayout.LayoutParams(-1, -1))
}

/** m2.26：卡片内容列（无底色，外形由 [shell] 画）；高度 = 用户缩放出的高度，放不下时自己长高（[CardColumn]）。 */

internal fun PhoneCapsule.Host.buildCard() = CardColumn(ctx).apply {
    setPadding(pad, px(4), pad, px(4))
    addView(header)
    addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
    addView(actions, LinearLayout.LayoutParams(-1, -2))
    addView(controls, LinearLayout.LayoutParams(-1, -2))
    addView(takeoverBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    addView(attachMenu, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    addView(chipsRow, LinearLayout.LayoutParams(-1, px(CHIP_DP)).apply { topMargin = px(8) })
    addView(steerRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    addView(backToApp, LinearLayout.LayoutParams(-1, px(CapsuleStyle.TOUCH_DP)))
    body = middle
    squeeze = moreScroll
}

/** 外形：球 ⇄ 卡片的形变、裁剪、阴影都在这一个轮廓上（[CapsuleShell]）。 */

internal fun PhoneCapsule.Host.buildShell() = CapsuleShell(ctx, st, floatingGlass).apply {
    addView(card, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.START))
    addView(grips, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.START))
}

/**
 * 窗口根（「舞台」）。m2.26：Android 14+ 舞台一直铺满屏幕，只有卡片那块可触摸（setTouchableRegion），
 * 形变 / 拖动 / 缩放都只在窗口里改图层和布局，整个生命周期不改窗口几何；Android 10–13 平时窗口 = 卡片 + 四周空边，
 * 只在形变和拖动 / 缩放手势期间铺满，松手后一次 updateViewLayout 落到最终位置。
 */

internal fun PhoneCapsule.Host.buildCardFrame() = CapsuleStageRoot(ctx).apply {
    addView(shell, FrameLayout.LayoutParams(-1, -1))
}
