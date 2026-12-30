package app.hoshino.harness.squad

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import app.hoshino.harness.squad.SquadCoordinator.Lease
import app.hoshino.harness.squad.SquadCoordinator.Live
import app.hoshino.harness.squad.SquadCoordinator.PublicAnswer

internal suspend fun SquadCoordinator.submit(id: String, message: String, selected: Set<String>, files: List<SquadFile> = emptyList()) {
    val clean = message.trim()
    require(clean.length <= 2500 && (clean.isNotEmpty() || files.isNotEmpty())) { "请输入消息或添加附件，正文最多 2,500 字" }
    require(files.size <= SQUAD_MAX_FILES && files.distinctBy { it.info.id }.size == files.size) { "每次最多 3 个附件" }
    val prompt = clean.ifEmpty { if (files.any { it.info.readable }) "请阅读我刚发到群里的可读附件。" else
        "我把原件发到了群里。仅通知有哪些文件，不要声称已读取原件。" }
    var targets: Pair<Live, List<Lease>>? = null
    lock.withLock {
        val room = room(id)
        check(!room.paused) { "工作室已暂停，请先恢复" }
        if(clean.isEmpty() && files.isNotEmpty() && files.none { it.info.readable }) {
            replace(id) { it.copy(lines=it.lines+line("").copy(files=files.map { f -> f.info })) }
            return
        }
        check(transport.connected) { "内核未连接；未发送、也不会自动补发" }
        val current = active[id]
        if (current != null) {
            check(!current.stopping) { "正在停止成员" }
            check(files.isEmpty()) { "附件不能作为插话；请等本轮结束或暂停后再发" }
            val chosen = SquadPlan.from(clean, room.members.map { it.seat }, selected, RoomMode.Mention)
                .rounds.map { it.seat.id }
            targets = current to chosen.map { checkNotNull(current.turns[it]) {
                "点名的成员还没开始发言，或已发言结束；这条插话没有发送"
            } }
            return@withLock
        }
        check(active.isEmpty()) { "已有其他工作室在运行，请先暂停它" }
        val plan = SquadPlan.from(clean, room.members.map { it.seat }, selected, room.mode, room.rounds)
        // Copy only public lines from this room. A later failure may retire a member's
        // private kernel session; its public role and conversation should still continue.
        val history = SquadContinuity.history(room)
        val requirements = plan.requiredSteps()
        val steps = plan.rounds.map { RoomStep(it.id, it.seat.id, it.phase, requirements.getValue(it.id)) }
        replace(id) { it.copy(lines = it.lines + line(clean).copy(files = files.map { f -> f.info }), steps = steps) }
        val run = uuid()
        val startGate = CompletableDeferred<Unit>()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                startGate.await()
                execute(id, run, prompt, plan, requirements, files.toList(), history)
            } finally {
                withContext(NonCancellable) {
                    lock.withLock {
                        if (active[id]?.id == run) {
                            active.remove(id)
                            settle(id) { current -> current.copy(steps = current.steps.map {
                                if (it.status in setOf(RoomStepStatus.Running, RoomStepStatus.Waiting))
                                    it.copy(status = RoomStepStatus.Cancelled, detail = "已停止分派") else it
                            }) }
                        }
                    }
                }
            }
        }
        active[id] = Live(run, job)
        startGate.complete(Unit)
    }
    targets?.let { (origin, leases) ->
        var delivered = 0
        for (lease in leases) {
            val accepted = lease.steerFence.withLock {
                val eligible = lock.withLock {
                    active[id] === origin && !origin.stopping && !room(id).paused &&
                        origin.turns[lease.member] === lease && !lease.ended
                }
                if (!eligible) return@withLock false
                withTimeoutOrNull(3500) {
                    try { transport.steer(lease.session, clean); true }
                    catch (e: CancellationException) { currentCoroutineContext().ensureActive(); false }
                    catch (_: Exception) { false }
                } == true
            }
            if (accepted) delivered++
        }
        if (delivered > 0) lock.withLock {
            settle(id) { it.copy(lines = it.lines + line("插话（已入队 $delivered/${leases.size}）："+clean)) }
        }
        check(delivered == leases.size) { "已确认入队 $delivered/${leases.size}；未确认的不会自动补发" }
    }
}

internal suspend fun SquadCoordinator.pause(id: String) {
    var job: Job? = null
    try {
        lock.withLock {
            active[id]?.let { it.stopping = true; job = it.job }
            replace(id) { it.copy(paused = true) }
        }
    } finally {
        job?.cancel()
        // Closing the UI during Stop must not make already-running work detach from cleanup.
        withContext(NonCancellable) { job?.join() }
    }
}

private suspend fun SquadCoordinator.execute(id: String, run: String, task: String, plan: RunPlan,
                            requirements: Map<String, List<String>>, files: List<SquadFile>, history: List<JSONObject>) {
    val roundsById = plan.rounds.associateBy { it.id }
    suspend fun block(blocked: List<Round>, accepted: Set<String>) {
        if (blocked.isEmpty()) return
        lock.withLock {
            settle(id) { room ->
                val byId = room.steps.associateBy { it.id }
                val byMember = room.members.associateBy { it.seat.id }
                room.copy(steps = room.steps.map { s ->
                    val r = blocked.firstOrNull { it.id == s.id } ?: return@map s
                    val names = requirements.getValue(r.id).filterNot(accepted::contains)
                        .mapNotNull { byId[it]?.member?.let(byMember::get)?.seat?.name }.distinct()
                    s.copy(status = RoomStepStatus.Blocked, detail = when {
                        r.phase == RoundRole.Statement -> "该成员上一轮未完成；不自动重试"
                        r.phase == RoundRole.Synthesis && plan.rounds.none { it.phase == RoundRole.Plan && it.id in accepted } ->
                            "主持未完成规划；保留其他成员的建议，不再向主持发送汇总"
                        r.phase == RoundRole.Synthesis && plan.rounds.none { it.phase == RoundRole.Draft && it.id in accepted } ->
                            "没有已确认的分工产出；未发起汇总"
                        else -> "依赖未完成：${names.joinToString("、").ifBlank{"前序任务"}}；未发送"
                    })
                })
            }
        }
    }
    suspend fun speak(r: Round, confirmed: Map<String, PublicAnswer>, failed: Set<String>): PublicAnswer? {
        val context = confirmed.entries.takeLastHandoffs(r, roundsById).map { (key, reply) ->
            val source = roundsById.getValue(key)
            JSONObject().put("成员", reply.speaker).put("分工", source.seat.role)
                .put("步骤", key).put("环节", source.phase.handoffLabel())
                .put("已确认的回复节选", SquadContinuity.excerpt(reply.body, 1150))
        }
        val missing = failed.map { key ->
            val dropped = roundsById.getValue(key)
            JSONObject().put("成员", dropped.seat.name).put("环节", dropped.phase.handoffLabel())
                .put("状态", "未确认完成，不可视作已交付")
        }
        val independent = r.phase == RoundRole.Draft && requirements.getValue(r.id).any { it !in confirmed }
        val hasPeer = confirmed.keys.any { roundsById.getValue(it).seat.id != r.seat.id }
        return runRound(id, run, r, task, context, missing, history, plan, independent,
            plan.discussionFocus(r, hasPeer), files)
    }
    val accepted = if (plan.rounds.first().phase == RoundRole.Statement) {
        plan.discuss<PublicAnswer>(discussionGrace, skip = { block(listOf(it), emptySet()) }, speak = ::speak)
    } else {
        val evidence = linkedMapOf<String, PublicAnswer>()
        val failed = linkedSetOf<String>()
        for (batch in plan.independentWaves()) {
            currentCoroutineContext().ensureActive()
            val (ready, blocked) = batch.partition { plan.canDispatch(it, requirements.getValue(it.id), evidence.keys) }
            block(blocked, evidence.keys)
            val confirmed = evidence.toMap()
            val missing = failed.toSet()
            val outcomes = coroutineScope { ready.map { r -> async { r to speak(r, confirmed, missing) } }.awaitAll() }
            failed += blocked.map { it.id }
            for ((r, answer) in outcomes) if (answer == null) failed += r.id else evidence[r.id] = answer
        }
        evidence.keys
    }
    lock.withLock {
        if (active[id]?.id == run) {
            active.remove(id)
            val count = accepted.size
            val total = plan.rounds.size
            settle(id) { room -> room.copy(lines = room.lines + note(
                if (count == total) if (plan.rounds.first().phase == RoundRole.Statement) "讨论已结束。" else "讨论已结束。实际执行结果以验收记录为准。"
                else "本次完成 $count/$total 个步骤，剩余步骤见任务板；不会自动重试。"
            )) }
        }
    }
}

/** Keep earliest shared premise and this speaker's last position even in a 5×2 room. */
private fun Set<Map.Entry<String, PublicAnswer>>.takeLastHandoffs(
    r: Round, all: Map<String, Round>
): List<Map.Entry<String, PublicAnswer>> {
    if (size <= 8) return toList()
    val keep = linkedSetOf(first().key)
    lastOrNull { all.getValue(it.key).seat.id == r.seat.id }?.let { keep += it.key }
    for (entry in toList().asReversed()) {
        if (keep.size >= 8) break
        keep += entry.key
    }
    return filter { it.key in keep }
}
