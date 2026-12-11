package app.hoshino.harness.squad

/** A stage describes what the app observed, not a guess about the selected provider. */
internal enum class SquadDispatchStep(val label: String, val notYetPrompted: Boolean = true) {
    Connection("本地内核连接"),
    Config("模型配置"),
    OpenSession("本地成员会话"),
    FollowSession("本地会话事件订阅"),
    Isolation("群聊权限隔离"),
    ModelSelection("本地模型选择"),
    Attachment("本地附件准备"),
    Submit("内核接收消息", false),
    EventStart("本地轮次开始事件", false),
    TurnEnd("轮次结束", false),
    Storage("本地群聊记录", false),
}

/** Dsh may report a precise pre-dispatch stage without exposing untrusted raw response data. */
internal class SquadDispatchException(
    val step: SquadDispatchStep,
    val userDetail: String,
    val invalidatesSession: Boolean = false,
    cause: Throwable? = null,
) : IllegalStateException(userDetail, cause) {
    fun display(): String = "${step.label}：$userDetail"
}

/**
 * A previous voice in a discussion is useful context, not a required dependency.
 * Within each discussion pass and multi-mention action, members can run independently.
 * Repeating the same voice after it has already failed would be an automatic extra attempt.
 */
internal fun RunPlan.independentWaves(): List<List<Round>> = when (rounds.firstOrNull()?.phase) {
    RoundRole.Directed -> listOf(rounds)
    RoundRole.Statement -> {
        val voices = rounds.map { it.seat.id }.distinct().size
        if (singlePassOpener() != null) {
            // Wait for only one opening voice. A missing opener changes the context,
            // never the eligibility of the remaining independent responders.
            listOf(rounds.take(1), rounds.drop(1))
        } else rounds.chunked(voices)
    }
    else -> batches
}

/** The same ordering boundary drives execution and the member's pre-dispatch status. */
internal fun <T> singlePassOpener(
    pass: List<T>, phase: (T) -> RoundRole, member: (T) -> String,
): T? = pass.firstOrNull()?.takeIf {
    pass.size > 1 && pass.all { phase(it) == RoundRole.Statement } &&
        pass.distinctBy(member).size == pass.size
}

internal fun RunPlan.singlePassOpener(): Round? = singlePassOpener(rounds, Round::phase) { it.seat.id }

/** Ephemeral prompt guidance only; it never assigns new work or escalates permission. */
internal fun RunPlan.singlePassFocus(round: Round, confirmedOpening: Boolean): String? {
    val all = rounds
    if (round.phase != RoundRole.Statement || singlePassOpener() == null) return null
    return when (val index = all.indexOf(round)) {
        -1 -> null
        0 -> "先给一个主张和成立所需的主要条件，留出值得后续成员验证的分歧。"
        else -> {
            val focus = listOf("找一个会改变结论的反例", "给一个能马上执行的验证步骤",
                "提出一个有明确取舍的备选", "检查一个前面容易忽略的边界")[index - 1]
            if (confirmedOpening) "点出开场发言中的一条具体主张；结合自己的职责，$focus。不要猜测其他并行成员的回复。"
            else "没有已确认的开场结论。只依据用户原题与自己的职责，$focus；不要编造他人观点。"
        }
    }
}

internal fun RunPlan.requiredSteps(): Map<String, List<String>> = buildMap {
    val earlierVoice = mutableMapOf<String, String>()
    independentWaves().forEachIndexed { index, batch ->
        for (round in batch) put(round.id, when (round.phase) {
            RoundRole.Plan, RoundRole.Directed -> emptyList()
            RoundRole.Statement -> listOfNotNull(earlierVoice.put(round.seat.id, round.id))
            RoundRole.Draft, RoundRole.Critique, RoundRole.Synthesis ->
                batches.getOrNull(index - 1).orEmpty().map { it.id }
        })
    }
}

/** Review what was actually delivered. A failed parallel draft is missing evidence, not
 * a reason to discard healthy siblings or to retry that draft on its own. */
internal fun RunPlan.canDispatch(round: Round, requirements: List<String>, accepted: Set<String>): Boolean = when (round.phase) {
    // The user supplied both a real question and each seat's role. A missing plan
    // downgrades drafts to independent advice; it does not silence healthy contributors.
    // Synthesis, in contrast, must not re-call the failed lead or imply a full plan.
    RoundRole.Draft -> true
    RoundRole.Critique -> requirements.any(accepted::contains)
    RoundRole.Synthesis -> rounds.any { it.phase == RoundRole.Plan && it.id in accepted } &&
        rounds.any { it.phase == RoundRole.Draft && it.id in accepted }
    else -> requirements.all(accepted::contains)
}

internal fun RoundRole.handoffLabel(): String = when (this) {
    RoundRole.Plan -> "拆解"
    RoundRole.Draft -> "分工产出"
    RoundRole.Critique -> "审阅"
    RoundRole.Synthesis -> "汇总"
    RoundRole.Statement -> "讨论"
    RoundRole.Directed -> "回应点名"
}
