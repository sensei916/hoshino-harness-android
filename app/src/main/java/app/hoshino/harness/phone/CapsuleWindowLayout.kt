// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.os.Build
import android.view.View
import android.view.ViewGroup

internal fun PhoneCapsule.Host.sizeMode(): CapsuleSize.Mode = when {
    controller.manual.active.value != null && controller.display.value != null -> CapsuleSize.Mode.Takeover
    controller.display.value != null -> CapsuleSize.Mode.Screen
    else -> CapsuleSize.Mode.Chat
}

internal fun PhoneCapsule.Host.landscape(): Boolean = currentOrientation() == DisplayOrientation.Landscape

internal fun PhoneCapsule.Host.sizeLimits(mode: CapsuleSize.Mode = sizeMode()) = ctx.resources.displayMetrics.let { CapsuleSize.limits(it.widthPixels, it.heightPixels, it.density, mode) }

/** 当前模式记住的尺寸（没有就用默认），夹到当前屏幕的范围里。 */
internal fun PhoneCapsule.Host.savedSize(mode: CapsuleSize.Mode = sizeMode()): Pair<Int, Int> {
    val dm = ctx.resources.displayMetrics
    val saved = CapsuleSize.decode(prefs.getString(CapsuleSize.prefKey(mode, landscape()), null))
    return saved?.let { CapsuleSize.clampSize(it.first, it.second, sizeLimits(mode)) } ?: CapsuleSize.default(dm.widthPixels, dm.heightPixels, dm.density, mode, landscape())
}

/** 换模式（对话 ⇄ 虚拟屏 ⇄ 接管、横竖屏）时套用该模式的尺寸。 */
internal fun PhoneCapsule.Host.applyModeSize() {
    val (w, h) = savedSize()
    applySize(w, h)
}

internal fun PhoneCapsule.Host.applySize(w: Int, h: Int) {
    cardW = w; cardH = h
    val mode = sizeMode()
    card.minBody = px(if (mode == CapsuleSize.Mode.Chat) CapsuleSize.MIN_BODY_CHAT_DP else CapsuleSize.MIN_BODY_SCREEN_DP)
    card.maxHeight = sizeLimits(mode).maxH
    card.sizeTo(w, h)
    grips.sizeTo(w, h)
    layoutCard()
}

/** 卡片实际外框（屏幕坐标）：高度以排版结果为准（内容多时会比 [cardH] 高）。 */
internal fun PhoneCapsule.Host.cardScreenBox(): Box {
    val h = if (card.height > 0 && !card.isLayoutRequested) card.height else cardH
    return Box.of(cardX, cardY - imeLift, cardW.toFloat(), h.toFloat())
}

/** 舞台坐标里的卡片外框。 */
internal fun PhoneCapsule.Host.cardLocalBox(): Box = cardScreenBox().offset(-originX.toFloat(), -originY.toFloat())

/** 摆卡片：只改子视图位移（RenderNode 属性），静止时外形 = 卡片外框。 */
internal fun PhoneCapsule.Host.layoutCard() {
    val b = cardLocalBox()
    card.translationX = b.l; card.translationY = b.t
    grips.translationX = b.l; grips.translationY = b.t
    if (!morphing) shell.setShape(b, cardCorner)
    updateTouchRegion()
}

/** 排版后高度变了（「更多」「请你决定」出现、自动长高）：重新夹到屏幕里，更新外形和可触摸区。 */
internal fun PhoneCapsule.Host.onCardLaidOut() {
    if (!cardAdded && !cardFrame.isAttachedToWindow) { layoutCard(); return }
    val b = cardScreenBox()
    val dm = ctx.resources.displayMetrics
    val (x, y) = CapsuleSize.clampPosition(cardX, b.t, b.w, b.h, dm.widthPixels, dm.heightPixels, edge)
    cardX = x; cardY = y + imeLift
    if (!stageFull && !gestureOn) fitWindow() else layoutCard()
}

/** Android 14+：只有卡片（含四角把手的外侧一圈）可触摸，其余透明区的触摸直接落到下面的 App。 */
internal fun PhoneCapsule.Host.updateTouchRegion() {
    if (Build.VERSION.SDK_INT < 34 || !cardFrame.isAttachedToWindow) return
    val sc = cardFrame.rootSurfaceControl ?: return
    if (!cardAdded || hiddenForPick) { sc.setTouchableRegion(android.graphics.Region()); return }
    val o = px(CapsuleStageRoot.CORNER_OUT_DP.toInt())
    val b = if (morphing) cardLocalBox() else shell.shape
    sc.setTouchableRegion(android.graphics.Region(b.l.toInt() - o, b.t.toInt() - o, b.r.toInt() + o, b.b.toInt() + o))
}

/** 窗口铺满（形变、拖动、缩放期间；Android 14+ 一直如此）。 */
internal fun PhoneCapsule.Host.stageFullOn() {
    gestureOn = true
    if (stageFull) return
    stageFull = true
    cardParams.x = 0; cardParams.y = 0; cardParams.width = ViewGroup.LayoutParams.MATCH_PARENT; cardParams.height = ViewGroup.LayoutParams.MATCH_PARENT
    originX = 0; originY = 0
    layoutCard()
    if (cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
}

/** 手势 / 形变结束：Android 10–13 一次 updateViewLayout 收回到卡片 + 空边；14+ 只更新可触摸区。 */
internal fun PhoneCapsule.Host.stageSettle() {
    gestureOn = false
    if (alwaysFull) { layoutCard(); return }
    fitWindow()
}

internal fun PhoneCapsule.Host.fitWindow() {
    if (alwaysFull) { layoutCard(); return }
    val b = cardScreenBox()
    val room = cardRoom + px(CapsuleStageRoot.CORNER_OUT_DP.toInt())
    val x = b.l.toInt() - room; val y = b.t.toInt() - room
    val w = b.w.toInt() + 2 * room; val h = b.h.toInt() + 2 * room
    stageFull = false
    originX = x; originY = y
    val changed = cardParams.x != x || cardParams.y != y || cardParams.width != w || cardParams.height != h
    cardParams.x = x; cardParams.y = y; cardParams.width = w; cardParams.height = h
    layoutCard()
    if (changed && cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
}

/** m2.19: with a virtual screen running the middle shows its picture; otherwise the conversation. Input stays at the bottom. */
internal fun PhoneCapsule.Host.mcpSource() = app.hoshino.harness.core.McpPreview.run { pinned.value ?: liveSource.value }

internal fun PhoneCapsule.Host.bindChatMode() {
    val vd = controller.display.value != null
    val source = mcpSource()
    if (source == null) showingMcp = false
    mcpButton.visibility = if (source == null) View.GONE else View.VISIBLE
    mcpButton.text = if (showingMcp) "返回" else "MCP"
    previewArea.visibility = if (vd && !showingMcp) View.VISIBLE else View.GONE
    chatScroll.visibility = if (vd || showingMcp) View.GONE else View.VISIBLE
    newChatButton.visibility = if (vd) View.GONE else View.VISIBLE
    applyControls()
    if (!vd && !showingMcp) renderChat()
    applyModeSize()
}

/** 控制行：有虚拟屏或任务在跑时才出现；「接管」和画面设置只在有虚拟屏时出现。 */
internal fun PhoneCapsule.Host.applyControls() {
    val vd = controller.display.value != null && !showingMcp
    val active = vd || controller.state.value.status != PhoneTaskState.Status.Idle || turnRunning()
    controls.visibility = if (active) View.VISIBLE else View.GONE
    takeButton.visibility = if (vd) View.VISIBLE else View.GONE
    screenSettings.visibility = if (vd) View.VISIBLE else View.GONE
    statusRow.visibility = if (vd || current.text.isNotEmpty()) View.VISIBLE else View.GONE
}

/** 截图测试用：不开窗口，按给定模式和尺寸把卡片摆在舞台中间（静止形状）。 */
@Suppress("unused")
internal fun PhoneCapsule.Host.updateLayoutForPreview(mode: String, w: Int, h: Int) {
    val dm = ctx.resources.displayMetrics
    originX = 0; originY = 0; stageFull = true
    card.minBody = px(if (mode == "chat") CapsuleSize.MIN_BODY_CHAT_DP else CapsuleSize.MIN_BODY_SCREEN_DP)
    card.maxHeight = dm.heightPixels - 2 * edge.toInt()
    cardW = w; cardH = h
    card.sizeTo(w, h); grips.sizeTo(w, h)
    cardX = (dm.widthPixels - w) / 2f; cardY = (dm.heightPixels - (if (card.height > 0) card.height else h)) / 2f
    card.alpha = 1f
    layoutCard()
}
