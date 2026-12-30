package app.hoshino.harness.core

import kotlinx.coroutines.flow.update

internal class SessionReducer(
    private val clock: () -> Long,
    private val wallClock: () -> Long,
    private val maxTrajectoryEntries: Int,
) {
    private fun elapsed(startedAt: Long): Long = if (startedAt <= 0L) 0L else (clock() - startedAt).coerceAtLeast(0L)

    private fun recoverElapsedStart(recordedAt: Long): Long? {
        val now = clock()
        val age = wallClock() - recordedAt
        // A replayed start can be anchored only if the timestamp is compatible with this boot.
        return (now - age).takeIf { age in 0..now }
    }

    private fun toolDuration(startedAt: Long, recordedAt: Long?, finishedAt: Long?): Long =
        if (recordedAt != null) finishedAt?.let { (it - recordedAt).coerceAtLeast(0L) } ?: 0L
        else elapsed(startedAt)

    // ------------------------------------------------------------------ 分组更新工具

    /** 追加一条新条目：用户消息开启新分组，其余进入最后一组。只复制最后一组。 */
    private fun SessionState.append(item: ChatItem): SessionState {
        val newGroup = item is ChatItem.User || turns.isEmpty()
        val nextTurns: List<TurnItems> = if (newGroup) {
            turns.addingTail(TurnItems(item.id, listOf(item)))
        } else {
            val last = turns.last()
            turns.replacingTail(TurnItems(last.key, last.items + item))
        }
        val mark = pendingTurn?.copy(groupKey = nextTurns.last().key)
        return copy(turns = nextTurns, turnMarks = if (mark == null) turnMarks else turnMarks + mark, pendingTurn = null)
    }

    /**
     * 去掉一条条目（断流重试前的半句、撤回的插话）。去掉的是开启一组的用户气泡且前面还有组时，
     * 组内其余条目并回上一组、指向这一组的轮次标记改指上一组；组空了就整组去掉。
     */
    private fun SessionState.discard(id: String): SessionState {
        val (t, i) = find(id) ?: return this
        val group = turns[t]
        val rest = group.items.filterIndexed { index, _ -> index != i }
        val heads = i == 0 && group.items[0] is ChatItem.User
        return when {
            heads && t > 0 -> {
                val prev = turns[t - 1]
                val merged = TurnItems(prev.key, prev.items + rest)
                copy(
                    turns = turns.toMutableList().also { it[t - 1] = merged; it.removeAt(t) },
                    turnMarks = turnMarks.map { if (it.groupKey == group.key) it.copy(groupKey = prev.key) else it },
                )
            }
            rest.isEmpty() -> copy(turns = turns.toMutableList().also { it.removeAt(t) }, turnMarks = turnMarks.filterNot { it.groupKey == group.key })
            else -> copy(turns = turns.toMutableList().also { it[t] = TurnItems(group.key, rest) })
        }
    }

    /** 在最近的分组里查找条目（流式条目总在最后一组；找不到再向前找）。 */
    private fun SessionState.find(id: String): Pair<Int, Int>? {
        for (t in turns.indices.reversed()) {
            val items = turns[t].items
            for (i in items.indices.reversed()) if (items[i].id == id) return t to i
        }
        return null
    }

    private inline fun SessionState.replace(id: String, block: (ChatItem) -> ChatItem): SessionState {
        val (t, i) = find(id) ?: return this
        val group = turns[t]
        val old = group.items[i]
        val updated = block(old)
        if (updated === old) return this
        val items = group.items.toMutableList().also { it[i] = updated }
        val changed = TurnItems(group.key, items)
        // A late approval/result may update an older turn. Never reuse the history marker then.
        val nextTurns = if (t == turns.lastIndex) turns.replacingTail(changed)
            else turns.toMutableList().also { it[t] = changed }
        return copy(turns = nextTurns)
    }

    private fun SessionState.traj(source: TrajSource, title: String, payload: CharSequence): SessionState {
        val seq = trajectorySeq + 1
        val entry = TrajectoryEntry(id = "t$seq", source = source, title = title, payload = TrajectorySummary.of(payload), at = System.currentTimeMillis())
        val next = if (trajectory.size >= maxTrajectoryEntries) trajectory.drop(trajectory.size - maxTrajectoryEntries + 1) + entry else trajectory + entry
        return copy(trajectory = next, trajectorySeq = seq)
    }

    private fun timedSubagents(tasks: List<SubTask>, previous: List<SubTask>): List<SubTask> {
        val oldTasks = previous.associateBy { it.id }
        return tasks.map { task ->
            val oldTask = oldTasks[task.id]
            val oldSteps = oldTask?.steps.orEmpty().associateBy { it.id }
            task.copy(
                elapsedStart = oldTask?.elapsedStart ?: task.startedAt.takeIf { it > 0 }?.let {
                    recoverElapsedStart(it) ?: clock()
                },
                steps = task.steps.map { step ->
                    step.copy(elapsedStart = oldSteps[step.id]?.elapsedStart ?: step.startedAt.takeIf { it > 0 }?.let {
                        recoverElapsedStart(it) ?: clock()
                    })
                },
            )
        }
    }

    fun reduceState(s: SessionState, e: HarnessEvent): SessionState = when (e) {
        is HarnessEvent.TurnStarted -> s.copy(
            running = true,
            currentTurnId = e.turnId,
            pendingTurn = TurnMark(
                e.turnId,
                groupKey = "",
                startedAt = e.at,
                elapsedStart = if (e.replayed) recoverElapsedStart(e.at) else clock(),
                replayed = e.replayed,
            ),
        )
        is HarnessEvent.UserMessage ->
            s.append(ChatItem.User(e.id, e.text, e.attachments, e.steer))
                .traj(TrajSource.User, if (e.steer) "插话 steer" else "用户消息", e.text)
        is HarnessEvent.SystemPrompt -> s.traj(TrajSource.System, "系统提示 · ${e.content.length} 字符", e.content)
        is HarnessEvent.ContextInjected -> s.traj(TrajSource.Context, e.label, e.content)
        is HarnessEvent.ThinkingDelta ->
            if (s.find(e.id) != null) s.replace(e.id) { if (it is ChatItem.Thinking) it.copy(content = it.content.append(e.delta), lastProgressAt = clock()) else it }
            else s.append(ChatItem.Thinking(e.id, StreamText.of(e.delta), true, clock(), 0L))
        is HarnessEvent.ThinkingDone -> {
            val t = s.find(e.id)?.let { (g, i) -> s.turns[g].items[i] } as? ChatItem.Thinking
            s.replace(e.id) { if (it is ChatItem.Thinking && it.running) it.copy(running = false, durationMs = e.durationMs.takeIf { ms -> ms > 0 } ?: elapsed(it.startedAt)) else it }
                .traj(TrajSource.Reasoning, "思考 ${e.durationMs / 1000}s", t?.content ?: "")
        }
        is HarnessEvent.AssistantDelta ->
            if (s.find(e.id) != null) s.replace(e.id) { if (it is ChatItem.Assistant) it.copy(content = it.content.append(e.delta)) else it }
            else s.append(ChatItem.Assistant(e.id, StreamText.of(e.delta), true))
        is HarnessEvent.AssistantDone -> {
            val a = s.find(e.id)?.let { (g, i) -> s.turns[g].items[i] } as? ChatItem.Assistant
            s.replace(e.id) { if (it is ChatItem.Assistant && it.streaming) it.copy(streaming = false) else it }
                .let { if (a != null && a.streaming) it.traj(TrajSource.System, "助手回复", a.content) else it }
        }
        is HarnessEvent.ToolCallStarted -> {
            val startedAt = if (e.recordedAt != null) recoverElapsedStart(e.recordedAt) ?: 0L else clock()
            val item: ChatItem = if (e.kind == ToolKind.Bash) {
                ChatItem.Terminal(e.id, e.summary, "", ToolStatus.Running, null, e.autoApproved, callId = e.callId, startedAt = startedAt, recordedAt = e.recordedAt)
            } else {
                ChatItem.Tool(e.id, e.name, e.summary, OutputTail.head(e.input), "", ToolStatus.Running, inputLength = e.input.length.toLong(), callId = e.callId, autoApproved = e.autoApproved, startedAt = startedAt, recordedAt = e.recordedAt)
            }
            s.append(item).copy(stats = s.stats.copy(toolCalls = s.stats.toolCalls + 1))
                .traj(TrajSource.ToolCall, e.name, e.input)
        }
        is HarnessEvent.ToolCallOutput -> s.replace(e.id) {
            when (it) {
                is ChatItem.Tool -> it.copy(output = OutputTail.append(it.output, e.delta), outputLength = it.outputLength + e.delta.length, lastProgressAt = clock())
                is ChatItem.Terminal -> it.copy(output = OutputTail.append(it.output, e.delta), outputLength = it.outputLength + e.delta.length, lastProgressAt = clock())
                else -> it
            }
        }
        is HarnessEvent.ToolCallFinished -> {
            var out: String = ""
            var total = 0L
            s.replace(e.id) {
                when (it) {
                    is ChatItem.Tool -> it.copy(status = e.status, durationMs = toolDuration(it.startedAt, it.recordedAt, e.at)).also { t -> out = t.output; total = t.outputLength }
                    is ChatItem.Terminal -> it.copy(status = e.status, exitCode = e.exitCode, durationMs = toolDuration(it.startedAt, it.recordedAt, e.at)).also { t -> out = t.output; total = t.outputLength }
                    else -> it
                }
            }.traj(TrajSource.ToolResult, "结果 · ${e.status.label}" + if (total > out.length) " · 共 $total 字符（内存保留末尾）" else "", out)
        }
        is HarnessEvent.FileDiff ->
            s.append(ChatItem.Diff(e.id, e.path, e.lines, DiffState.Pending))
                .traj(TrajSource.ToolResult, "修改 ${e.path}", "${e.lines.count { it.type == DiffLineType.Add }} 行新增 · ${e.lines.count { it.type == DiffLineType.Remove }} 行删除")
        is HarnessEvent.DiffResolved ->
            s.replace(e.id) { if (it is ChatItem.Diff) it.copy(state = e.state) else it }
        is HarnessEvent.ApprovalRequested ->
            s.append(ChatItem.Approval(e.id, e.title, e.detail, e.command, null, e.oneShot))
                .traj(TrajSource.System, "请求审批", e.command)
        is HarnessEvent.ApprovalResolved ->
            s.replace(e.id) { if (it is ChatItem.Approval) it.copy(decision = e.decision) else it }
                .traj(TrajSource.User, "审批 · ${e.decision.label}", e.id)
        is HarnessEvent.QuestionAsked ->
            s.append(ChatItem.Question(e.id, e.header, e.question, e.options, e.allowFreeText, null))
                .traj(TrajSource.ToolCall, "ask_user_question", e.question)
        is HarnessEvent.QuestionAnswered ->
            s.replace(e.id) { if (it is ChatItem.Question) it.copy(answer = e.answer) else it }
                .traj(TrajSource.User, "回答", e.answer)
        is HarnessEvent.TodosUpdated ->
            if (s.find(e.id) != null) s.replace(e.id) { if (it is ChatItem.Todos) it.copy(title = e.title, items = e.items) else it }
            else s.append(ChatItem.Todos(e.id, e.title, e.items))
        is HarnessEvent.SubagentsUpdated -> {
            val previous = s.find(e.id)?.let { (group, index) -> s.turns[group].items[index] } as? ChatItem.Subagents
            val tasks = if (e.id.startsWith(UltraProgress.PREFIX)) timedSubagents(e.tasks, previous?.tasks.orEmpty()) else e.tasks
            if (previous != null) s.replace(e.id) { previous.copy(tasks = tasks) }
            else s.append(ChatItem.Subagents(e.id, e.title, e.workflow, tasks))
                .traj(TrajSource.Subagent, e.title, tasks.joinToString("\n") { "· ${it.agent}: ${it.title}" })
        }
        is HarnessEvent.GoalUpdated ->
            if (s.find(e.id) != null) s.replace(e.id) { if (it is ChatItem.GoalCard) it.copy(goal = e.goal) else it }
            else s.append(ChatItem.GoalCard(e.id, e.goal))
        is HarnessEvent.ScheduleCreated ->
            s.append(ChatItem.ScheduleCard(e.id, e.schedule))
                .traj(TrajSource.ToolCall, "schedule_create", e.schedule.title)
        is HarnessEvent.Notice -> if (s.find(e.id) != null) s else s.append(ChatItem.Notice(e.id, e.text))
        is HarnessEvent.UsageReported -> s.append(ChatItem.UsageFooter("usage-${e.turnId}", e.usage)).copy(
            stats = s.stats.copy(
                turns = s.stats.turns + 1,
                inputTokens = s.stats.inputTokens + e.usage.inputTokens,
                outputTokens = s.stats.outputTokens + e.usage.outputTokens,
                cacheReadTokens = s.stats.cacheReadTokens + e.usage.cacheReadTokens,
                reasoningTokens = s.stats.reasoningTokens + e.usage.reasoningTokens,
                totalDurationMs = s.stats.totalDurationMs + e.usage.durationMs,
            ),
        )
        is HarnessEvent.ContextUsageChanged -> s.copy(contextUsage = e.usage)
        is HarnessEvent.FileDelivered -> {
            val i = s.deliveries.indexOfFirst { it.id == e.file.id }
            s.copy(deliveries = if (i < 0) s.deliveries + e.file else s.deliveries.toMutableList().also { it[i] = e.file })
        }
        is HarnessEvent.ItemDiscarded -> s.discard(e.id)
        is HarnessEvent.TurnFinished -> {
            // 运行中被中断：把仍在运行的条目收尾（只改动含运行条目的分组，其余分组保持同一实例）。
            val turns = if (!e.cancelled && s.turns.lastOrNull()?.items?.none { it.isRunning() } != false) s.turns else s.turns.map { group ->
                if (group.items.none { it.isRunning() }) group else TurnItems(group.key, group.items.map {
                    when (it) {
                        is ChatItem.Thinking -> if (it.running) it.copy(running = false, durationMs = elapsed(it.startedAt)) else it
                        is ChatItem.Assistant -> if (it.streaming) it.copy(streaming = false) else it
                        is ChatItem.Tool -> if (it.status == ToolStatus.Running) it.copy(status = ToolStatus.Failed, durationMs = toolDuration(it.startedAt, it.recordedAt, e.at)) else it
                        is ChatItem.Terminal -> if (it.status == ToolStatus.Running) it.copy(status = ToolStatus.Failed, durationMs = toolDuration(it.startedAt, it.recordedAt, e.at)) else it
                        else -> it
                    }
                })
            }
            val now = clock()
            val unassigned = s.pendingTurn?.let { pending ->
                s.turns.lastOrNull()?.let { group -> pending.copy(groupKey = group.key) }
            }
            val marks = (if (unassigned == null) s.turnMarks else s.turnMarks + unassigned).map { mark ->
                if (mark.turnId != e.turnId || mark.finishedAt != 0L) mark
                else {
                    val duration = if (mark.replayed) e.at?.let { (it - mark.startedAt).coerceAtLeast(0L) }
                        else mark.elapsedStart?.let { (now - it).coerceAtLeast(0L) }
                    mark.copy(finishedAt = e.at ?: now, elapsedMs = duration)
                }
            }
            val base = s.copy(turns = turns, running = false, currentTurnId = null, pendingTurn = null, turnMarks = marks)
            if (e.cancelled) base.append(ChatItem.Notice("stop-${e.turnId}", "已停止本轮运行")) else base
        }
    }

    private fun ChatItem.isRunning() = when (this) {
        is ChatItem.Thinking -> running
        is ChatItem.Assistant -> streaming
        is ChatItem.Tool -> status == ToolStatus.Running
        is ChatItem.Terminal -> status == ToolStatus.Running
        else -> false
    }
}
