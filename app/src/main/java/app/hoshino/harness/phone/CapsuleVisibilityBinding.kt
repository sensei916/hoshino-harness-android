// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.view.View
import app.hoshino.harness.core.approvalChoices
import app.hoshino.harness.core.Hoshino
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.hoshino.harness.phone.PhoneCapsule.Approval
import app.hoshino.harness.phone.CapsuleMetrics.GREEN

internal fun PhoneCapsule.Host.ownApp(): Boolean = PhoneCapsule.inApp.value > 0 || foreground.value == ctx.packageName

internal fun PhoneCapsule.Host.wanted(): Pair<Boolean, Boolean> {
    policyRecheck = null
    if (device.locked.value) return false to true
    // m2.27：选附件挂起期间（含结果刚回来的宽限期）卡片一律保留，不看前台是谁（治本「点添加图片后悬浮球消失」）。
    if (CapsuleAttachInbox.holdsCard) return true to false
    val manual = controller.manual.active.value != null
    // m2.9.4: inside Hoshino (or while an in-app virtual screen is shown) the overlay never appears, even during a takeover.
    if (ownApp()) return false to true
    if (foreground.value == ctx.packageName && !manual) return false to false
    val s = controller.state.value
    val now = System.currentTimeMillis()
    val needsYou = approvals.value.isNotEmpty() || questions.value.isNotEmpty() || PhoneTakeover.of(ctx).pending.value != null || manual
    val phoneActive = s.status != PhoneTaskState.Status.Idle
    val running = turnRunning()
    // A task is "on" while the phone is driven, or the turn runs and the phone was touched recently (m2.11 smart mode).
    val on = needsYou || phoneActive || (running && lastPhoneAt?.let { now - it < BallPolicy.IDLE_GRACE_MS } == true)
    if (taskOn && !on) { finishedAt = now; snoozed = false }
    if (!taskOn && on) { finishedAt = null; stepBase = s.stepCount }
    taskOn = on
    val d = BallPolicy.decide(BallPolicy.Input(ballMode.mode.value, phoneActive, needsYou, running, lastPhoneAt, finishedAt, snoozed, cardAdded, now))
    policyRecheck = d.recheckAt
    showDone(d.done)
    return d.want to (ballMode.mode.value == BallMode.Off)
}

/** ✓ on the ball for a moment after the task ended (smart / always mode). */
internal fun PhoneCapsule.Host.showDone(done: Boolean) {
    if (done == doneShown) return
    doneShown = done
    updateFace(lastNeedsYou)
    if (done) { indicator(GREEN); setTucked(false); showFace(1f) } else render(controller.state.value, approvals.value.size + questions.value.size + (if (PhoneTakeover.of(ctx).pending.value != null) 1 else 0), PhoneTakeover.of(ctx).pending.value, controller.manual.active.value != null)
}

/** 「本次任务隐藏」: tuck the ball away until this task ends; anything that needs the user still brings it back. */
internal fun PhoneCapsule.Host.snooze() {
    snoozed = true
    closePanel()
    toast("这次任务先隐藏悬浮球；需要你时会再出现，或看通知")
    refreshVisibility()
}

/** The ball window is added once and removed once per debounced change; state only updates its content. */
internal fun PhoneCapsule.Host.refreshVisibility() {
    val (want, immediate) = wanted()
    val d = visibility.update(want, System.currentTimeMillis(), immediate)
    hideJob?.cancel(); hideJob = null
    listOfNotNull(d.recheckAt, policyRecheck).minOrNull()?.let { at -> hideJob = scope.launch { delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16); refreshVisibility() } }
    if (d.changed) {
        if (d.shown && !dotAdded) { runCatching { wm.addView(dot, dotParams); dotAdded = true }; if (dotAdded) overlay.on(OverlayState.Event.Show); scheduleFade() }
        if (!d.shown) {
            // 胶囊收起（进了 Hoshino、打开应用内虚拟屏、锁屏）：说到一半的话丢掉、麦克风放开，不和应用内的输入栏抢
            capsuleVoice.abort()
            // Screen off / locked: nobody can operate the picture any more, so hand back before hiding.
            val own = ownApp()
            if (!own && controller.manual.active.value != null) controller.endManualTakeover()
            if (immediate && !own) model.screenOff()
            closePanel()
            if (dotAdded) { runCatching { wm.removeView(dot) }; dotAdded = false; overlay.on(OverlayState.Event.Hide) }
        }
    } else if (d.shown && !dotAdded) {
        runCatching { wm.addView(dot, dotParams); dotAdded = true }
    }
    model.visibility(dotAdded)
    notifyVisibility(dotAdded)
    bindPreview()
}

internal fun PhoneCapsule.Host.render(s: PhoneTaskState, count: Int, takeover: PhoneTakeover.Pending?, manual: Boolean) {
    val needsYou = count > 0 || s.status == PhoneTaskState.Status.NeedsUser || s.status == PhoneTaskState.Status.Approval || takeover != null
    // 说着话时它换成「你来处理」：这段话直接丢掉（不憋着发出去），麦克风放开
    if (takeover != null && capsuleVoice.active) capsuleVoice.abort("这一步要你来处理，刚才的话没有发出去")
    indicator(when { needsYou || manual || s.status == PhoneTaskState.Status.WaitingUnlock -> st.warn; s.status == PhoneTaskState.Status.Working -> st.accent; else -> null })
    // Only wake the ball when it starts needing you; re-flashing on every emission was the "blinking".
    if (needsYou && !lastNeedsYou) scheduleFade()
    lastNeedsYou = needsYou
    updateFace(needsYou)
    model.taskActivity(s.status != PhoneTaskState.Status.Idle || turnRunning(), android.os.SystemClock.elapsedRealtime())
    title.text = when (s.status) {
        PhoneTaskState.Status.Working -> "正在操作 " + (s.app ?: "")
        PhoneTaskState.Status.NeedsUser -> "需要你处理"
        PhoneTaskState.Status.Approval -> "等你同意"
        PhoneTaskState.Status.WaitingForUser -> "等待你操作"
        PhoneTaskState.Status.TakenOver -> if (manual) "你在操作 · AI 已暂停" else "交给你了"
        PhoneTaskState.Status.WaitingUnlock -> "等待解锁"
        PhoneTaskState.Status.Idle -> if (count > 0) "共 $count 件事" else if (turnRunning()) "思考中 " + (s.app ?: "") else "Hoshino"
    } + if (count > 1) " · 共 $count 件" else ""
    val recent = s.stepsForDisplay(controller.debugSteps)
    current.text = recent.lastOrNull() ?: if (turnRunning()) "等待模型下一步" else if (controller.display.value != null) "空闲" else ""
    steps.text = recent.dropLast(1).reversed().joinToString("\n") { "· $it" }
    steps.visibility = if (recent.size > 1) View.VISIBLE else View.GONE
    reason.text = if (takeover != null) "" else s.reason.orEmpty()
    reason.visibility = if (reason.text.isNullOrBlank()) View.GONE else View.VISIBLE
    takeButton.text = when { takeover != null -> "处理好了，继续"; !manual -> "接管"; autoTakeover.mode == AutoTakeoverModel.Mode.Auto -> "保持接管"; else -> "交还 AI" }
    takeButton.isEnabled = takeover != null || manual || controller.display.value != null
    showTakeover(takeover?.acceptsInput ?: manual)
    takeButton.alpha = if (takeButton.isEnabled) 1f else 0.4f
    // m2.29 每屏一个主操作：有「请你决定」时主操作是决定区第一个按钮，接管退为次按钮。
    ui.restyle(takeButton, if (count > 0 && !manual) CapsuleWidgets.Kind.Secondary else CapsuleWidgets.Kind.Primary)
    tick()
    applyControls()
    actions.removeAllViews()
    // Only the most urgent thing gets buttons (CU4): takeover, then approval, then question.
    // m2.25：一块浅底的「请你决定」区：一行说明 + 一排胶囊，第一个是主操作（实色），其余浅填充。
    if (takeover != null) {
        decision("这一步要你来：" + takeover.reason.ifBlank { "请在 App 里完成" }, listOfNotNull(
            if (!takeover.movedToMain) "我来处理" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Take) } else null,
            "跳过" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Skip) },
        ))
    } else approvals.value.firstOrNull()?.let { a ->
        // Same choices and labels as the chat approval card and the notification (approvalChoices).
        decision("${a.title}：${a.command}".take(240), approvalChoices(a.oneShot).map { d -> d.label to { respond(a, d) } })
    } ?: questions.value.firstOrNull()?.let { q ->
        decision(q.text.take(300), q.options.take(4).map { o -> o.take(12) to { answer(q, o) } })
    }
}
