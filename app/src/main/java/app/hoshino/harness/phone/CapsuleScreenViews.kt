// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

internal fun PhoneCapsule.Host.buildPreviewBox(): FrameLayout = object : FrameLayout(ctx) {
    // m2.25：圆角只靠 outline 裁剪一次（硬件加速下抗锯齿）；m2.23 在 dispatchDraw 里又 clipPath 一次，
    // 硬件画布上 clipPath 与 outline 的边缘采样不同，两层叠出锯齿 / 毛边。现在只有软件画布（截图、无硬件加速）才补裁一次。
    private val clip = android.graphics.Path()
    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (canvas.isHardwareAccelerated) { super.dispatchDraw(canvas); drawGuide(canvas); return }
        clip.reset(); clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), screenCorner, screenCorner, android.graphics.Path.Direction.CW)
        val save = canvas.save(); canvas.clipPath(clip); super.dispatchDraw(canvas); drawGuide(canvas); canvas.restoreToCount(save)
    }
    private val track = CursorTrack()
    private fun drawGuide(canvas: android.graphics.Canvas) {
        val d = controller.display.value ?: return
        val mark = controller.guide.value ?: return
        if (mark.draw(canvas,d,PreviewTransform(d.width,d.height,width,height),resources.displayMetrics.density,track)) {
            postInvalidateOnAnimation()
        }
    }
}.apply {
    background = GradientDrawable().apply { cornerRadius = screenCorner; setColor(0xFF0B0B0C.toInt()) }
    outlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, screenCorner) }
    }
    clipToOutline = true
    addView(placeholder, FrameLayout.LayoutParams(-1, -1))
    addView(liveView, FrameLayout.LayoutParams(-1, -1))
    addView(fallbackView, FrameLayout.LayoutParams(-1, -1))
    addView(frameOverlay, FrameLayout.LayoutParams(-1, -1))
}

internal fun PhoneCapsule.Host.buildStatusRow() = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    addView(current, LinearLayout.LayoutParams(0, -2, 1f)); addView(elapsed)
}

internal fun PhoneCapsule.Host.buildSteerRow() = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(attachButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { rightMargin = px(CapsuleStyle.GAP_DP) })
    // 键盘发送键提交（与 Mika 一致）；有字或有附件时右侧多一个发送键。
    addView(input, LinearLayout.LayoutParams(0, px(CapsuleStyle.TOUCH_DP), 1f))
    addView(sendButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
}

internal fun PhoneCapsule.Host.buildTakeoverBar() = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL; visibility = View.GONE
    addView(takeoverHint, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
    addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("返回") { sendKey(KeyEvent.KEYCODE_BACK) }, ui.pill("回车") { sendKey(KeyEvent.KEYCODE_ENTER) }, ui.pill("删除") { sendKey(KeyEvent.KEYCODE_DEL) }))
    addView(takeInput, LinearLayout.LayoutParams(-1, px(CapsuleStyle.TOUCH_DP)).apply { topMargin = px(8) })
}

internal fun PhoneCapsule.Host.groupLabel(text: String) = ui.caption(text, st.ink3).apply { textSize = 12f; setPadding(px(4), px(12), 0, px(6)) }

/** 只在有虚拟屏时才有意义的设置（方向、帧率、缩放复位、预览诊断）。 */

internal fun PhoneCapsule.Host.buildScreenSettings() = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    addView(groupLabel("画面方向"))
    addView(ui.row(CapsuleStyle.GAP_DP, *orientationButtons.values.toTypedArray()))
    // m2.27：帧率 ± 与「零拷贝预览」诊断行删掉（开发者向，普通用户不需要；帧率仍可在 设置 → 虚拟屏 调）。
}

/** m2.18/m2.25「更多」：默认收起；主操作只有 停止 / 接管，其余全部在这里。 */

internal fun PhoneCapsule.Host.buildMoreBox() = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    addView(screenSettings)
    addView(groupLabel("悬浮球"))
    // m2.27：「显示：智能」循环按钮删掉（与 设置 → 悬浮球 重复）；这里只留本次隐藏。
    addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("本次任务隐藏") { snooze() }))
    addView(groupLabel("卡片"))
    // m2.26：所有模式都能拖四个角 / 双指缩放；这里一键回到当前模式的默认大小。收起同样走「吸进球里」。
    addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("恢复默认大小") { resetSize() }, ui.pill("收起为悬浮球") { collapse() }))
    addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
}

internal fun PhoneCapsule.Host.toggleMore() = showControls(!controlsShown)

internal fun PhoneCapsule.Host.buildControlRow() = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    addView(stopButton, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f))
    addView(takeButton, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
    addView(moreButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
}

internal fun PhoneCapsule.Host.buildControls() = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL; visibility = View.GONE; isClickable = true
    addView(statusRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8); leftMargin = px(4); rightMargin = px(4) })
    addView(reason, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2); leftMargin = px(4) })
    addView(controlRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
    addView(moreScroll, LinearLayout.LayoutParams(-1, -2))
}
