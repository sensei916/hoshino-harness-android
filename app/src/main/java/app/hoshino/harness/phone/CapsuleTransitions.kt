// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.View
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 球的可见圆（舞台坐标）。 */
internal fun PhoneCapsule.Host.ballBox(): Box {
    val cx = BallGeometry.centerX(dotParams.x, ballD, ballRoom).toFloat() - originX
    val cy = (dotParams.y + ballRoom + ballD / 2).toFloat() - originY
    return Box.circle(cx, cy, ballD / 2f)
}

internal fun PhoneCapsule.Host.bindMorph(p: Float) {
    morphFrames.frame(System.nanoTime())
    morphP = p
    val ball = ballBox()
    val s = CapsuleMorph.shape(ball, cardLocalBox(), p)
    shell.setShape(s, CapsuleMorph.radius(cardCorner, p, s), CapsuleMorph.fill(st.ball, st.card, p), dot.labelText, CapsuleMorph.labelAlpha(p))
    val a = CapsuleMorph.contentAlpha(p)
    card.alpha = a; grips.alpha = a
}

internal fun PhoneCapsule.Host.springMorph(target: Float, initialVelocity: Float, end: () -> Unit) {
    val opening = target == 1f
    val from = if (morphing) morphP else 1f
    val velocity = if (morphAnim?.isRunning == true) morphVelocity else initialVelocity
    morphAnim?.cancel()
    val response = CapsuleMorph.response(st.motion) * if (opening) 1f else 0.75f
    if (response <= 0f || !cardFrame.isAttachedToWindow) {
        end()
        return
    }
    val damping = if (opening) CapsuleMorph.DAMPING else 0.96f
    val spring = CapsuleMorph.Spring(from, target, velocity, response, damping)
    val seconds = spring.settleSeconds().coerceAtLeast(0.016f)
    val millis = (seconds * 1000).toLong()
    morphing = true
    morphOpening = opening
    updateTouchRegion()
    val generation = ++morphGen
    fun finish() {
        morphVelocity = 0f
        applyMorph(target)
        end()
    }
    morphAnim = android.animation.ValueAnimator.ofFloat(0f, seconds).apply {
        duration = millis
        interpolator = linear
        addUpdateListener {
            val time = it.animatedValue as Float
            morphVelocity = spring.velocity(time)
            applyMorph(spring.value(time).coerceIn(0f, 1.05f))
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (!cancelled && generation == morphGen) finish()
            }
        })
        start()
    }
    scope.launch {
        delay(millis + 500)
        if (generation == morphGen && morphing && morphAnim?.isRunning != true) finish()
    }
}

internal fun PhoneCapsule.Host.endExpand() {
    if (morphFrames.frames > 0) { OverlayLog.add(morphFrames.summary("morph out")); morphFrames.reset() }
    overlay.on(OverlayState.Event.Settled)
    morphing = false
    morphP = 1f
    card.alpha = 1f
    grips.alpha = 1f
    stageSettle()
}

internal fun PhoneCapsule.Host.removeStage() {
    if (morphFrames.frames > 0) { OverlayLog.add(morphFrames.summary("morph in")); morphFrames.reset() }
    if (overlay.phase == OverlayState.Phase.Collapsing) overlay.on(OverlayState.Event.Swallowed)
    morphAnim?.cancel(); morphAnim = null
    morphing = false; gestureOn = false
    if (cardFrame.isAttachedToWindow) runCatching { wm.removeView(cardFrame) }
}

internal fun PhoneCapsule.Host.expand(withControls: Boolean = false) {
    if (cardAdded) { if (withControls && !controlsShown) showControls(true); return }
    if (model.mode == BallPanelModel.Mode.Ball) model.tapBall()
    if (model.mode != BallPanelModel.Mode.Panel) return
    OverlayLog.add("card: expand")
    overlay.on(OverlayState.Event.Expand)
    // m2.25：控制行按状态常驻，「更多」默认收起；withControls 不再打开「更多」（球单击就是展开卡片）。
    controlsShown = false
    moreScroll.visibility = View.GONE
    attachMenuShown(false)
    applyChatMode()
    placePanel()
    val animate = st.motion > 0f
    // 收起还没吸完又展开：原地反向（同一个窗口、同一个形状），不摘窗口、不闪。
    val reuse = cardFrame.isAttachedToWindow
    hideBall()
    stageFullOn()
    if (reuse) {
        cardAdded = true
        if (animate) springMorph(1f, 0f, ::endExpand) else endExpand()
    } else {
        if (animate) { morphing = true; morphOpening = true; applyMorph(0f) } else { morphing = false; card.alpha = 1f; grips.alpha = 1f; layoutCard() }
        runCatching { wm.addView(cardFrame, cardParams); cardAdded = true }
        if (!cardAdded) { showBall(instant = true); return }
        if (animate) {
            // 新窗口第一帧（形状 = 球，与球重合）画完，再把球藏起、开始吐出：交接那一帧看不出两样东西。
            cardFrame.post { cardFrame.postOnAnimation { if (cardAdded && morphing && morphOpening && morphAnim?.isRunning != true) { dot.face = 0f; springMorph(1f, CapsuleMorph.EXPAND_V0, ::endExpand) } } }
        } else { dot.face = 0f; endExpand() }
    }
    // 窗口挂上后第一时间把可触摸区收到卡片（Android 14+，否则铺满的透明舞台会挡住下面的 App）。
    cardFrame.post { updateTouchRegion() }
    bindPreview()
    tickJob?.cancel()
    tickJob = scope.launch { while (isActive) { tick(); delay(100) } }
}

/**
 * Minimize to the ball (✕ / double tap / 下滑标题栏 / 点卡片外 / 「更多」里的收起): every entry is swallowed into the
 * ball. An automatic takeover (自由操作) is handed back first; a takeover the user made sticky with 「接管」 is refused.
 */
internal fun PhoneCapsule.Host.collapse() {
    if (autoTakeover.mode == AutoTakeoverModel.Mode.Auto && controller.manual.active.value != null) {
        controller.endManualTakeover()
        model.takeoverChanged(false)
    }
    if (!model.collapse()) { toast("接管中不能收起，先点「交还」"); return }
    closePanel()
    refreshVisibility()
}

internal fun PhoneCapsule.Host.closePanel() {
    focusable(false)
    attachMenuShown(false)
    tickJob?.cancel(); tickJob = null
    mcpPane.show(null)
    unbindPreview()
    // m2.27：挂起中被收起（如锁屏）：先撤掉隐藏，结果回来时 attachResult 会把卡片重新吐出来。
    if (hiddenForPick) setHiddenForPick(false)
    if (cardAdded) {
        OverlayLog.add("card: close")
        overlay.on(OverlayState.Event.Collapse)
        cardAdded = false
        updateTouchRegion()
        // 吸进球心；形状正好变成球的那一帧，球原地出现（不淡入），下一帧摘掉卡片窗口。
        if (st.motion > 0f && cardFrame.isAttachedToWindow) {
            stageFullOn()
            springMorph(0f, -2f) { if (!cardAdded) { showBall(instant = true); cardFrame.postOnAnimation { if (!cardAdded) removeStage() } } }
        } else { removeStage(); showBall(instant = true) }
    }
    model.takeoverChanged(controller.manual.active.value != null)
    if (model.mode == BallPanelModel.Mode.Panel) model.collapse()
    if (!ballHidden) scheduleFade()
}
