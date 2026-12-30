package app.hoshino.harness.phone

import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/**
 * Runs 1..20 known steps in a row without asking the model between them. Each step resolves its target on
 * the current screen, passes the irreversible check (stops with [PendingApproval] unless the exact step on
 * the exact screen was approved), executes, then waits by code for its expectation (text appears/gone,
 * app in front, screen quiet). Stops early on a chooser, a screen that needs the user, a missing target,
 * a stop request, or a failed action.
 *
 * Every acted step also reports a [StepTiming] (resolve / act / wait / read / total, A-7). The timing only
 * reads [PhonePort.now] around the existing calls; it never adds a wait, a read or a retry.
 */
class StepRunner(
    private val port: PhonePort,
    private val gate: ApprovalGate,
    private val noApproval: NoApprovalBypass? = null,
    private val stopRequested: () -> String? = { null },
    private val enforceGates: Boolean = false,
    private val macro:Boolean=false,
) {
    private val gated: Boolean get() = enforceGates && noApproval == null

    // Per-step accumulators for A-7 timing; reset at the start of every step. Only touched by timed* below.
    private var readMs = 0L
    private var waitMs = 0L

    private suspend fun timedRead(): ScreenSnapshot { val t = port.now(); try { return port.read() } finally { readMs += port.now() - t } }
    private suspend fun timedWaitQuiet(quietMs: Long, timeoutMs: Long): Boolean { val t = port.now(); try { return port.waitQuiet(quietMs, timeoutMs) } finally { waitMs += port.now() - t } }
    private suspend fun timedAwaitEvent(probe: ChangeProbe, seen: Long, timeoutMs: Long): Boolean { val t = port.now(); try { return probe.awaitEventAfter(seen, timeoutMs) } finally { waitMs += port.now() - t } }
    private suspend fun timedStableChange(probe: ChangeProbe, capMs: Long): ChangeWait.Result {
        val t = port.now()
        try { return probe.awaitStableChange(capMs) } finally { waitMs += port.now() - t }
    }

    private class Acted(val outcome: ActionOutcome, val started: Long, val actMs: Long, val settled: Settled?)

    suspend fun run(steps: List<PhoneStep>, appLabel: String? = null): StepsResult {
        val results = mutableListOf<StepResult>()
        // 287: skip redundant pre-launch port.read() (which triggers blank-display OCR on cold start) when
        // free mode begins with open_app; open_app does not resolve against the current screen.
        stopRequested()?.let { return StepsResult(results, 0, it, null, null, null, null, 0L, null) }
        val firstRead = port.now()
        var screen: ScreenSnapshot? = if (!gated && steps.firstOrNull()?.kind == StepKind.open_app) null else port.read()
        val initialScreen = screen
        val initialReadMs = port.now() - firstRead
        fun result(done: List<StepResult>, stoppedAt: Int?, reason: String?, pending: PendingApproval? = null, chooser: Chooser? = null, needsUser: NeedsUser? = null, screen: ScreenSnapshot? = null) =
            StepsResult(done, stoppedAt, reason, pending, chooser, needsUser, screen, initialReadMs, initialScreen)
        for ((i, original) in steps.withIndex()) {
            val stepStart = port.now()
            readMs = 0L; waitMs = 0L
            stopRequested()?.let { return result(results, i, it, screen = screen) }
            if (screen == null && original.kind != StepKind.open_app) screen = timedRead()
            val cur = screen
            val step = if(macro && cur!=null)MacroVm.repair(original,cur) else original
            if (gated && cur != null) {
                SystemScreens.chooser(cur, appLabel)?.let { c ->
                    val picking = step.kind == StepKind.tap && (step.ref != null && c.options.any { it.ref == step.ref } || step.target != null)
                    if (!picking) return result(results, i, "chooser", chooser = c, screen = cur)
                }
            }
            val target = if (cur == null) null else when (val r = resolve(step, cur)) {
                is Resolved.Fail -> return result(results + StepResult(i, step.describe(), false, r.why), i, r.why, screen = cur)
                is Resolved.Ok -> r.element
            }
            val irreversible = cur?.let { IrreversibleDetector.classify(step, it, target) }
            if ((enforceGates || noApproval != null) && cur != null) {
                if (step.kind == StepKind.type && (target?.password == true || (target == null && cur.elements.any { it.focused && it.password }))) {
                    if (noApproval != null) noApproval.record("password", cur.packageName)
                    else return result(results, i, "password", needsUser = NeedsUser("password", "typing into a password field is left to the user"), screen = cur)
                }
                handsOnly(step, cur)?.let { n ->
                    if (noApproval != null) noApproval.record(n.reason, cur.packageName)
                    else return result(results, i, "needs_user", needsUser = n, screen = cur)
                }
                irreversible?.let { hit ->
                    if (noApproval != null) noApproval.record("irreversible:" + hit.action.name, cur.packageName)
                    else {
                        if (hit.action == IrrevAction.pay) return result(results, i, "payment", needsUser = NeedsUser("payment", "payment is always done by the user: ${hit.matched}"), screen = cur)
                        val fp = fingerprint(step, hit, cur, target)
                        if (!gate.consume(fp)) return result(results, i, "approval_required", pending = PendingApproval(i, step.describe(), hit.action, hit.matched, fp, cur.packageName), screen = cur)
                    }
                }
            }
            // One subscription and one timeout for the entire step, including any alternate input.
            val a = port.watch { probe ->
                act(step, target, cur, steps.getOrNull(i + 1), probe, irreversible != null)
            }
            val outcome = a.outcome
            val end = port.now()
            val timing = StepTiming(a.started - stepStart, a.actMs, waitMs, readMs, end - stepStart)
            val met = a.settled?.met
            results += StepResult(i, step.describe(), outcome.ok, outcome.detail, end - a.started, met, timing,
                a.settled?.change, outcome.openedInMs)
            if (!outcome.ok) {
                return result(results, i, outcome.detail ?: "action failed",
                    screen = a.settled?.screen ?: runCatching { port.read() }.getOrNull() ?: cur)
            }
            val afterStep = a.settled!!.screen
            screen = afterStep
            if (met == false) return result(results, i, "expectation not met within ${step.expect?.timeoutMs}ms", screen = afterStep)
            if (gated) {
                SystemScreens.needsUser(afterStep)?.let { n -> if (i < steps.lastIndex) return result(results, i + 1, "needs_user", needsUser = n, screen = afterStep) }
            }
        }
        return result(
            results,
            null,
            null,
            screen = screen,
            chooser = if (gated && screen != null) SystemScreens.chooser(screen, appLabel) else null,
            needsUser = if (gated && screen != null) SystemScreens.needsUser(screen) else null,
        )
    }

    private class Settled(val met: Boolean?, val screen: ScreenSnapshot, val change: ChangeWait.Result?)

    /** Each accepted route can advance only once, even if a port reports an unexpected transport. */
    private fun alternate(
        attempt: PhoneStep, route: TapRoute, target: UiElement?, before: ScreenSnapshot, irreversible: Boolean,
    ): TapRoute? {
        if (irreversible || port.exactExpect || before.secure || attempt.retry == TapRoute.Hold ||
            target?.let { it.password || !it.enabled || it.editable || it.checked != null || it.selected } == true)
            return null
        return when {
            attempt.kind == StepKind.long_press -> if (route == TapRoute.Node) TapRoute.Hold else null
            attempt.kind != StepKind.tap -> null
            attempt.retry == null && (route == TapRoute.Node || route == TapRoute.Point) -> TapRoute.Gesture
            route == TapRoute.Gesture && target?.longClickable == true && !TapGeometry.isPoint(attempt) -> TapRoute.Hold
            else -> null
        }
    }

    private suspend fun act(
        step: PhoneStep, target: UiElement?, before: ScreenSnapshot?, next: PhoneStep?,
        probe: ChangeProbe, irreversible: Boolean,
    ): Acted {
        if (before != null && (step.kind == StepKind.tap || step.kind == StepKind.long_press)) {
            TapGeometry.point(step, target, before.width, before.height)?.let { probe.trackTap(it.first, it.second) }
        }
        val started = port.now()
        var actMs = 0L
        var deadline = Long.MAX_VALUE
        var attempt = step
        var routes = ""
        while (true) {
            val t = port.now()
            val out = stopRequested()?.let { ActionOutcome(false, it) } ?: if (attempt.retry == null)
                port.perform(attempt, target)
            else withTimeoutOrNull(deadline - t) { port.perform(attempt, target) }
                ?: ActionOutcome(false, "tap retry timed out")
            val acted = port.now()
            actMs += acted - t
            if (!out.ok) return Acted(out, started, actMs, null)
            if (attempt.retry == null) deadline = acted + (step.expect?.timeoutMs ?: ChangeWait.CAP_MS)
            val route = out.tapRoute
            val retry = if (route != null && before != null) alternate(attempt, route, target, before, irreversible) else null
            val checkAt = if (retry != null && step.expect != null)
                acted + noEventCap(before) else Long.MAX_VALUE
            val s = settle(step, probe, out, before, next, deadline, checkAt)
            if (route == null || before == null) return Acted(out, started, actMs, s)
            routes = if (routes.isEmpty()) route.name else "$routes→${route.name}"
            stopRequested()?.let { return Acted(ActionOutcome(false, it), started, actMs, s) }
            val changed = s.change?.changed == true || !ActionEffects.sameScreen(before, s.screen)
            // Quiet alone also holds when the input never arrived.
            val expected = s.met == true && step.expect?.let { it.text != null || it.gone != null || it.app != null } == true
            val visual = !changed && !expected && probe.visualChange()
            val confirmed = changed || visual || expected
            val duration = if (retry == TapRoute.Hold) AndroidPhoneScreen.LONG_PRESS_MS else AndroidPhoneScreen.TAP_MS
            if (!confirmed && retry != null && port.now() + duration + ChangeWait.POLL_MS <= deadline &&
                !probe.clickAcknowledged() && probe.events() == 0L && SystemScreens.needsUser(before) == null &&
                (resolve(step, s.screen) as? Resolved.Ok)?.element == target) {
                attempt = step.copy(retry = retry)
                continue
            }
            // An early checkpoint must not shorten the caller's explicit expectation timeout.
            val final = if (s.met == false && port.now() < deadline)
                settle(step, probe, out, before, next, deadline, Long.MAX_VALUE) else s
            val change = when {
                s.change != null -> s.change.copy(changed = changed || visual, waitedMs = waitMs,
                    treeChanged = s.change.treeChanged || changed && !s.change.changed,
                    frameChanged = s.change.frameChanged || visual)
                visual -> ChangeWait.Result(true, false, true, true, waitMs)
                else -> null
            }
            val result = when {
                confirmed || s.met == false -> if (attempt.retry == null) out else out.copy(detail = routes)
                probe.clickAcknowledged() -> out.copy(detail = "$routes received; no visible change")
                else -> out.copy(ok = false, detail = "no_effect: $routes unconfirmed")
            }
            return Acted(result, started, actMs, Settled(final.met, final.screen, change))
        }
    }

    /**
     * 287: when a multi-step batch has no explicit `expect` on step i, but step i+1 requires a new target
     * (resource_id, text target, or focused input field) that was NOT present before step i, return a
     * precondition predicate so settle can wake on the first a11y event and advance without sleeping a full 250ms quiet window.
     */
    private fun nextPrecondition(before: ScreenSnapshot?, next: PhoneStep?): ((ScreenSnapshot) -> Boolean)? {
        if (next == null) return null
        if (next.resourceId != null && (before == null || resolve(next, before) is Resolved.Fail)) {
            return { cur -> (before == null || cur.hash != before.hash) && resolve(next, cur) is Resolved.Ok }
        }
        if (next.target != null && (before == null || resolve(next, before) is Resolved.Fail)) {
            return { cur -> (before == null || cur.hash != before.hash) && resolve(next, cur) is Resolved.Ok }
        }
        if (before != null && next.kind == StepKind.type && next.ref == null && next.target == null && next.resourceId == null && next.x == null &&
            before.elements.none { it.editable && it.focused }) {
            return { cur -> cur.elements.any { it.editable && it.focused } }
        }
        return null
    }

    /**
     * After an action: wait for the expectation, or (no expectation) until the screen settled, judged against the screen
     * before the action ([ChangeWait]). Returns (met?, screen, change verdict).
     */
    private suspend fun settle(
        step: PhoneStep,
        probe: ChangeProbe,
        outcome: ActionOutcome,
        before: ScreenSnapshot?,
        nextStep: PhoneStep?,
        deadline: Long,
        checkAt: Long,
    ): Settled {
        val e = step.expect
        if (e == null) {
            val readyForNext = nextPrecondition(before, nextStep)
            // 287: openApp() already ran LaunchReady and verified the app is in front & interactive;
            // skip redundant ChangeWait unless the next step in a batch awaits a target not yet rendered.
            if (step.kind == StepKind.open_app && outcome.openedInMs != null &&
                outcome.detail?.contains("not interactive") != true && outcome.detail?.contains("could not confirm") != true) {
                val snap = timedRead()
                if (readyForNext == null || readyForNext(snap)) {
                    val changed = before == null || snap.hash != before.hash || snap.packageName != before.packageName
                    return Settled(null, snap, ChangeWait.Result(changed = changed, treeChanged = changed, frameChanged = false, settled = true, waitedMs = 0L))
                }
            }
            if (readyForNext != null) {
                val waitStart = port.now()
                var firstHash: Long? = before?.hash
                while (true) {
                    val seen = probe.events()
                    val s = timedRead()
                    if (firstHash == null) firstHash = s.hash
                    if (readyForNext(s)) {
                        val changed = before == null || s.hash != before.hash || s.packageName != before.packageName || s.texts != before.texts
                        return Settled(null, s, ChangeWait.Result(changed = true, treeChanged = changed, frameChanged = false, settled = true, waitedMs = waitMs))
                    }
                    if (stopRequested() != null) return Settled(null, s, null)
                    val now = port.now()
                    val noEventCap = noEventCap(before ?: s)
                    if (now >= deadline || (seen == 0L && now - waitStart >= noEventCap && s.hash == firstHash)) {
                        val changed = before == null || s.hash != before.hash || s.packageName != before.packageName || s.texts != before.texts
                        return Settled(null, s, ChangeWait.Result(changed = changed, treeChanged = changed, frameChanged = false, settled = false, waitedMs = waitMs))
                    }
                    timedAwaitEvent(probe, seen, minOf(deadline - now, NEXT_STEP_POLL_MS))
                }
            }
            val change = timedStableChange(probe, (deadline - port.now()).coerceAtLeast(0))
            return Settled(null, timedRead(), change)
        }
        while (true) {
            // Read the event count before reading the screen: an event that lands after the read wakes the wait below.
            val seen = probe.events()
            val until = if (seen == 0L) minOf(checkAt, deadline) else deadline
            val s: ScreenSnapshot
            if (e.quiet) {
                val quiet = timedWaitQuiet(QUIET_MS, (until - port.now()).coerceAtLeast(0))
                s = timedRead()
                if (quiet && conditionsMet(e, s)) return Settled(true, s, null)
            } else {
                s = timedRead()
                if (conditionsMet(e, s) && (!port.exactExpect || e.text == null ||
                    s.elements.count { it.name == e.text && it.enabled && !it.ocr } == 1)) return Settled(true, s, null)
                if (gated && (SystemScreens.chooser(s) != null || SystemScreens.needsUser(s) != null)) return Settled(null, s, null)
            }
            val left = until - port.now()
            if (left <= 0 || stopRequested() != null) return Settled(false, s, null)
            timedAwaitEvent(probe, seen, left)
        }
    }

    companion object {
        const val QUIET_MS = 400L
        const val SETTLE_MAX_MS = 2_500L
        const val NEXT_STEP_POLL_MS = 100L

        internal fun noEventCap(s: ScreenSnapshot?) =
            if (s?.elements?.any { it.clickable && !it.ocr } == true) 700L else ChangeWait.NO_EVENT_CAP_MS

        /**
         * A step the agent must not take on this screen whatever the approval mode: typing or clearing on any screen that
         * needs the user (password, login, verification code, captcha, payment), and tapping/long-pressing/swiping on a
         * captcha or payment screen (sliders, PIN pads). Reading, Back, keys, waiting and opening another app stay allowed
         * so the agent can still hand over or leave.
         */
        fun handsOnly(step: PhoneStep, s: ScreenSnapshot): NeedsUser? {
            val n = SystemScreens.needsUser(s) ?: return null
            val acting = when (step.kind) {
                StepKind.type, StepKind.clear -> true
                StepKind.tap, StepKind.long_press, StepKind.swipe -> n.reason == "captcha" || n.reason == "payment"
                else -> false
            }
            return if (acting) n else null
        }

        fun conditionsMet(e: Expectation, s: ScreenSnapshot): Boolean {
            val text = s.texts.joinToString("\n")
            if (e.text != null && !contains(text, e.text)) return false
            if (e.gone != null && contains(text, e.gone)) return false
            if (e.app != null && s.packageName != e.app) return false
            return true
        }

        private fun contains(haystack: String, needle: String) =
            haystack.filterNot(Char::isWhitespace).lowercase().contains(needle.filterNot(Char::isWhitespace).lowercase())

        fun fingerprint(step: PhoneStep, hit: Irreversible, s: ScreenSnapshot, target: UiElement?): String {
            val text = listOf(step.kind.name, step.ref, step.target, step.x, step.y, step.text?.hashCode(), step.enter, step.key, hit.action, hit.matched, s.packageName, target?.name, target?.cx, target?.cy).joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        }

        sealed interface Resolved { data class Ok(val element: UiElement?) : Resolved; data class Fail(val why: String) : Resolved }

        /** Finds the element a step acts on. Text targets prefer exact, then contained, then clickable; ambiguity fails. */
        fun resolve(step: PhoneStep, s: ScreenSnapshot): Resolved = StepTargetResolver.resolve(step, s)
    }
}
