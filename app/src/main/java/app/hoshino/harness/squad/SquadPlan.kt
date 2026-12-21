package app.hoshino.harness.squad

/** A bounded, deterministic schedule. Model output cannot add jobs, name tools, or extend a run. */
internal enum class RoomMode { Managed, Brainstorm, Mention }
internal enum class RoundRole { Plan, Draft, Critique, Synthesis, Statement, Directed }
internal data class Seat(val id: String, val name: String, val role: String)
internal data class Round(val id: String, val seat: Seat, val phase: RoundRole)
internal data class RunPlan(val batches: List<List<Round>>) {
    val rounds get() = batches.flatten()
}

internal object SquadPlan {
    const val MaxMembers = 5
    const val MaxRounds = 10
    const val MaxRecent = 4
    private val separator = Regex("[\\s@,，。；：:!?！？、;]+")

    fun from(text: String, seats: List<Seat>, selected: Set<String>, mode: RoomMode, discussionRounds: Int = 2): RunPlan {
        require(discussionRounds in 1..2)
        require(seats.size in 2..MaxMembers && seats.map { it.id }.toSet().size == seats.size)
        require(seats.map { it.name.lowercase(java.util.Locale.ROOT) }.toSet().size == seats.size)
        require(seats.all { it.name.isNotBlank() && !separator.containsMatchIn(it.name) })
        require(selected.all { key -> seats.any { it.id == key } })
        val explicit = seats.filter { s ->
            s.id in selected || Regex("(?:^|[\\s,，。；：:!?！？、;])@" +
                Regex.escape(s.name) + "(?=$|[\\s,，。；：:!?！？、;])").containsMatchIn(text)
        }
        var next = 1
        fun role(s: Seat, p: RoundRole) = Round("step-${next++}", s, p)
        val lead = seats.first()
        val tail = seats.last()
        val result = when {
            explicit.isNotEmpty() -> explicit.map { listOf(role(it, RoundRole.Directed)) }
            mode == RoomMode.Mention -> error("先点名至少一位成员")
            mode == RoomMode.Brainstorm -> List(discussionRounds) { seats.map { listOf(role(it, RoundRole.Statement)) } }.flatten()
            else -> listOf(
                listOf(role(lead, RoundRole.Plan)),
                (if (seats.size > 2) seats.subList(1, seats.lastIndex) else listOf(tail)).map { role(it, RoundRole.Draft) },
                listOf(role(tail, RoundRole.Critique)),
                listOf(role(lead, RoundRole.Synthesis)),
            )
        }
        require(result.flatten().size in 1..MaxRounds)
        return RunPlan(result)
    }

    fun instruction(phase: RoundRole) = when (phase) {
        RoundRole.Plan -> "按本次实际出场成员的职责拆解任务：把互补的问题交给对应成员，给出可核对的目标。不要给不存在的成员派工，不要声称运行了构建或改过文件。"
        RoundRole.Draft -> "负责自己的分工，写出可审查的方案、边界和验证方法。不要复述其他人的观点。"
        RoundRole.Critique -> "指出最值得修的一点，说明依据。只是建议就不要说已验证；没有实质分歧，不用硬挑问题。"
        RoundRole.Synthesis -> "直接回答用户最初的问题。提炼能用的决定和理由；只有会影响选择的分歧才值得提。不按人头复述，不把建议说成已交付。"
        RoundRole.Statement -> "没有前序回复时，直接从自己的职责给出观点；有已确认的同事发言时，接住其中一条具体判断，说明你补充或不同意什么及原因。不要虚构他人意见。"
        RoundRole.Directed -> "回应用户给你的具体问题。能直接回答就直接说；只有确实影响答案的假设才需要点明。"
    }
}
