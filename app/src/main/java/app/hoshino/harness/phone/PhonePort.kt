package app.hoshino.harness.phone

/** What the runner needs from a screen. The Android implementation reads accessibility windows of the agent display. */
interface PhonePort {
    val exactExpect: Boolean get() = false
    /** Fresh read with stable refs. */
    suspend fun read(): ScreenSnapshot
    /** Executes one action on the already-resolved [target] (null for point/back/key/open_app/scroll without target). */
    suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome
    /** Suspends until the UI changes (accessibility event) or [timeoutMs] passes; true when something changed. */
    suspend fun awaitChange(timeoutMs: Long): Boolean
    /** Suspends until no UI change for [quietMs] or [timeoutMs]; true when it became quiet. */
    suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean
    fun now(): Long

    /**
     * A-1: captures the tree hash and frame signature, subscribes to UI events of this display, and only then runs
     * [block] (the action and the wait after it) while the subscription is active, so the first events caused by
     * the action are never lost and the wait compares with the screen as it was **before** the action.
     *
     * The default is for ports that cannot watch (test fakes): it has no "before" baseline and falls back to
     * waiting for quiet after the action, i.e. the pre-WP-1 behaviour. [AndroidPhoneScreen] overrides it.
     */
    suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T = block(object : ChangeProbe {
        override suspend fun awaitStableChange(): ChangeWait.Result {
            val t = now()
            waitQuiet(StepRunner.QUIET_MS, StepRunner.SETTLE_MAX_MS)
            return ChangeWait.Result(changed = true, treeChanged = true, frameChanged = false, settled = true, waitedMs = now() - t)
        }
        override fun events(): Long = 0
        override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean = awaitChange(timeoutMs)
    })
}

/** The "before" baseline and event clock of one action ([PhonePort.watch]). */
interface ChangeProbe {
    /** Optional local frame check for icons smaller than the whole-screen luma grid. */
    fun trackTap(x: Int, y: Int) {}
    fun visualChange(): Boolean = false
    fun clickAcknowledged(): Boolean = false
    /** Waits by the [ChangeWait] rules and says whether the screen changed compared with before the action. */
    suspend fun awaitStableChange(): ChangeWait.Result
    suspend fun awaitStableChange(capMs: Long): ChangeWait.Result = awaitStableChange()
    /** Number of UI events seen since the subscription (before the action). */
    fun events(): Long
    /** Suspends until more than [seen] events were seen, or [timeoutMs]; true on a new event. Never misses an event that arrived after [seen] was read. */
    suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean
}

/** [openedInMs]: open_app only (A-5), from the launch request until the app was usable (or the wait ended). */
data class ActionOutcome(val ok: Boolean, val detail: String? = null, val openedInMs: Long? = null,
                         val tapRoute: TapRoute? = null)

/** 286/m2.9.2: receives each stop that no-approval / free mode let through (reason like "payment", package). */
fun interface NoApprovalBypass { fun record(reason: String, packageName: String?) }

/** Approval for one irreversible step, issued by the policy in the kernel and consumed exactly once. */
fun interface ApprovalGate { fun consume(fingerprint: String): Boolean }

data class PendingApproval(val index: Int, val step: String, val action: IrrevAction, val matched: String, val fingerprint: String, val packageName: String?)

/**
 * [timing]: where the step's time went (A-7); null when the step stopped before acting.
 * [change]: A-1 verdict of the wait after the action compared with the screen before it; null for steps that waited
 * for an expectation instead, for `wait` steps and for steps that did not act.
 */
data class StepResult(
    val index: Int, val step: String, val ok: Boolean, val detail: String? = null, val waitedMs: Long = 0, val met: Boolean? = null,
    val timing: StepTiming? = null, val change: ChangeWait.Result? = null, val openedInMs: Long? = null,
)

data class StepsResult(
    val results: List<StepResult>,
    val stoppedAt: Int?,
    val reason: String?,
    val pending: PendingApproval? = null,
    val chooser: Chooser? = null,
    val needsUser: NeedsUser? = null,
    val screen: ScreenSnapshot? = null,
    /** Milliseconds of the read before the first step (A-7). */
    val initialReadMs: Long = 0,
    val initialScreen: ScreenSnapshot? = null,
) {
    val completed: Boolean get() = stoppedAt == null
    /** Some acted step changed only the picture (self-drawn UI): [ActionEffects] must not call that no_effect. */
    val frameChanged: Boolean get() = results.any { it.change?.frameChanged == true }
}
