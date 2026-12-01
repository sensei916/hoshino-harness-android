package app.hoshino.harness.phone

/**
 * m2.27 选附件的「挂起」状态机（纯数据，JVM 可测）。
 *
 * m2.26 的问题（用户 2026-12-01 20:51「点击添加图片后悬浮球会莫名其妙消失或者闪退」）：
 *  - 选附件期间卡片靠 `picking` 一个布尔 + 前台包名判断去留。结果回传时先把 picking 置 false，
 *    此刻前台仍是 Hoshino 自己的透明蹦床 → `ownApp()` 为真 → 卡片立即被卸掉；没有任务在跑时 BallPolicy 也不再放出球 → 「消失」。
 *  - 超时兜底只认包名含 media / documentsui / photopicker；澎湃 OS 的选择器可能是 com.miui.gallery 等 → 4 秒后误判「没打开」，
 *    投递空结果、卡片盖回选择器上面。
 *
 * 现在：选择期间卡片处于独立的挂起状态，**只**由以下事件结束，与前台包名无关：
 *  - 蹦床回传结果（选中 / 取消 / 出错）→ [Phase.Returning]，卡片立即回来；蹦床销毁或 [RETURN_GRACE_MS] 后 → [Phase.Idle]；
 *  - 蹦床在 [LAUNCH_TIMEOUT_MS] 内没起来（被系统拦）→ 空结果、回来；
 *  - 蹦床没回传就销毁了（被系统回收）→ 空结果、回来；
 *  - 用户点球 / 手动取消 → 回来；
 *  - 兜底上限 [OPEN_CEILING_MS]（选择器开着十五分钟没有任何回音）→ 回来。
 * 挂起期间 [holdsCard] 为真：悬浮层可见性判断直接保留卡片（不看前台是谁）。
 */
class CapsulePickFlow {
    enum class Phase { Idle, Launching, Open, Returning }
    enum class End { Result, Cancelled, LaunchTimeout, TrampolineGone, Ceiling, User }

    var phase: Phase = Phase.Idle
        private set
    private var since = 0L
    private var trampolineAlive = false
    var lastEnd: End? = null
        private set

    /** 卡片该不该被留着（挂起或刚回来）。 */
    val holdsCard: Boolean get() = phase != Phase.Idle
    /** 卡片该不该藏起来、不可触摸（选择器在悬浮层下面）。 */
    val hidesCard: Boolean get() = phase == Phase.Launching || phase == Phase.Open

    fun start(now: Long): Boolean {
        if (phase == Phase.Launching || phase == Phase.Open) return false
        phase = Phase.Launching; since = now; trampolineAlive = false; lastEnd = null
        return true
    }

    /** 拉起失败（startActivity 抛异常）。 */
    fun launchFailed() { if (phase == Phase.Launching) end(End.Cancelled, 0L) }

    fun trampolineCreated(now: Long) {
        trampolineAlive = true
        if (phase == Phase.Launching || phase == Phase.Idle) { phase = Phase.Open; since = now }
    }

    /** 蹦床交回结果（含空结果 = 取消）。返回 true = 卡片应把结果收下（重复回传只认第一次）。 */
    fun result(now: Long, empty: Boolean): Boolean {
        if (phase == Phase.Returning || (phase == Phase.Idle && lastEnd != null && empty)) return false
        phase = Phase.Returning; since = now; lastEnd = if (empty) End.Cancelled else End.Result
        return true
    }

    /** 蹦床销毁。没回传就走了 = 被系统回收，按取消处理；已经回传 = 回到空闲。返回 true = 需要补一个空结果。 */
    fun trampolineDestroyed(now: Long): Boolean {
        trampolineAlive = false
        return when (phase) {
            Phase.Returning -> { phase = Phase.Idle; false }
            Phase.Launching, Phase.Open -> { end(End.TrampolineGone, now); true }
            Phase.Idle -> false
        }
    }

    /** 用户点了球 / 主动取消：不等选择器，卡片立刻回来。 */
    fun userCancel(now: Long) { if (phase != Phase.Idle) end(End.User, now) }

    /**
     * 定时检查。返回 true = 刚因为超时结束（需要补一个空结果）。
     * Returning 在蹦床已销毁或宽限期过后回到 Idle（只影响 [holdsCard]，不改卡片）。
     */
    fun tick(now: Long): Boolean = when (phase) {
        Phase.Launching -> if (!trampolineAlive && now - since >= LAUNCH_TIMEOUT_MS) { end(End.LaunchTimeout, now); true } else false
        Phase.Open -> if (now - since >= OPEN_CEILING_MS) { end(End.Ceiling, now); true } else false
        Phase.Returning -> { if (!trampolineAlive || now - since >= RETURN_GRACE_MS) phase = Phase.Idle; false }
        Phase.Idle -> false
    }

    /** 下一次需要 [tick] 的时间（null = 不需要）。 */
    fun nextCheckAt(): Long? = when (phase) {
        Phase.Launching -> since + LAUNCH_TIMEOUT_MS
        Phase.Open -> since + OPEN_CEILING_MS
        Phase.Returning -> since + RETURN_GRACE_MS
        Phase.Idle -> null
    }

    private fun end(why: End, now: Long) {
        lastEnd = why
        // 结束后留一个短宽限期（Returning）：蹦床此刻可能还在前台，期间卡片不因「前台是 Hoshino」被收掉。
        phase = if (trampolineAlive) Phase.Returning else Phase.Idle
        since = now
    }

    companion object {
        const val LAUNCH_TIMEOUT_MS = 4_000L
        const val OPEN_CEILING_MS = 15 * 60_000L
        const val RETURN_GRACE_MS = 1_500L
        /** 持久化的结果在多久内还算数（进程被杀重建后回到卡片）。 */
        const val PERSIST_TTL_MS = 30 * 60_000L
    }
}
