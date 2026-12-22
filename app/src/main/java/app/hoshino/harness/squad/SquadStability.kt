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

/** Mentions and managed stages keep their existing boundaries. Discussion uses the
 * event-driven relay: order gives speakers a chance to respond, not a hard dependency. */
internal fun RunPlan.independentWaves(): List<List<Round>> = when (rounds.firstOrNull()?.phase) {
    RoundRole.Directed -> listOf(rounds)
    RoundRole.Statement -> rounds.chunked(rounds.distinctBy { it.seat.id }.size)
    else -> batches
}

internal fun RunPlan.discussionFocus(round: Round, hasPeer: Boolean): String? {
    if (round.phase != RoundRole.Statement) return null
    val index = rounds.indexOfFirst { it.id == round.id }
    if (index < 0) return null
    val seats = rounds.distinctBy { it.seat.id }.size
    if (index == 0) return "直接说你怎么看，给一个具体理由。不要替后面的人预告他们会说什么。"
    if (index >= seats) return if (hasPeer)
        "这是你第二次发言。看自己上次之后别人补了什么，再决定是修正、推进，还是一句话表示不变；不要重写初稿。"
        else "这是你第二次发言，还没有别人的完整答复。没新信息就一句话说清，不要虚构共识。"
    val angle = listOf("留意一个可能改变判断的细节", "把建议落到一个具体例子或做法",
        "说说另一种选法的代价", "补上前面容易漏掉的一个条件")[(index-1) % 4]
    return if (hasPeer) "接着一位已经发言的同伴说，$angle。结合你的角色，不必逐条点评，也不用为了不同而反对。"
        else "还没有别人的完整观点，只依据用户原题与你的角色回答；$angle。不要编造别人的意见。"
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
