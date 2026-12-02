package app.hoshino.harness.phone

/**
 * m2.18 虚拟屏后台隔离：Android 一个 App 只有一个任务栈。Agent 在虚拟屏上用着抖音时，用户在主屏点开抖音，
 * 系统会把整个任务搬到主屏（Mika 的「切前台刷视频，后台任务就乱了」）。我们不跟用户抢：
 *  - 发现 Agent 的 App 跑到了主屏最上面 → 先让给用户（恢复它的声音和音频焦点，否则用户自己刷也是静音），Agent 原地等；
 *  - 用户切走（主屏最上面不再是它）→ 把任务搬回虚拟屏、重新静音，再继续这一步；
 *  - 等太久就如实告诉模型，不乱点。
 */
object SharedAppGuard {
    enum class Verdict { Fine, UserHasIt, UserLeft }

    /** [agentPkg] the app the agent opened; [agentTop]/[mainTop] the top packages of the agent and main displays now. */
    fun verdict(agentPkg: String?, agentTop: String?, mainTop: String?, waiting: Boolean): Verdict = when {
        agentPkg == null -> Verdict.Fine
        agentTop == agentPkg -> Verdict.Fine
        mainTop == agentPkg -> Verdict.UserHasIt
        waiting -> Verdict.UserLeft
        else -> Verdict.Fine
    }

    const val POLL_MS = 1_500L
    const val MAX_WAIT_MS = 180_000L
}
