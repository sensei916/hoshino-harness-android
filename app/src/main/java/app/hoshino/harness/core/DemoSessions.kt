package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun DemoClientState.nid(prefix: String) = "$prefix-${ids.incrementAndGet()}"

internal fun DemoClientState.now() = System.currentTimeMillis()

internal suspend fun DemoClientState.emit(e: HarnessEvent) = _events.emit(e)

// ---------------- 会话 ----------------

internal suspend fun DemoClientState.addWorkspace(name: String, path: String): Workspace {
    val ws = Workspace(nid("ws"), name, path)
    _workspaces.update { it + ws }
    return ws
}

internal suspend fun DemoClientState.createSession(workspaceId: String, presetId: String, tier: PermissionTier): SessionInfo {
    val s = SessionInfo(nid("s"), "新会话", workspaceId, presetId, tier, now(), now())
    _sessions.update { listOf(s) + it }
    return s
}

private fun DemoClientState.updateSession(id: String, block: (SessionInfo) -> SessionInfo) =
    _sessions.update { list -> list.map { if (it.id == id) block(it) else it } }

internal suspend fun DemoClientState.renameSession(sessionId: String, title: String) = updateSession(sessionId) { it.copy(title = title, updatedAt = now()) }

internal suspend fun DemoClientState.forkSession(sessionId: String): SessionInfo {
    val src = _sessions.value.first { it.id == sessionId }
    val s = src.copy(id = nid("s"), title = "${src.title}（分叉）", createdAt = now(), updatedAt = now(), running = false, parentId = src.id)
    _sessions.update { listOf(s) + it }
    return s
}

internal suspend fun DemoClientState.exportSession(sessionId: String): String {
    delay(400)
    return "/storage/emulated/0/Download/Hoshino/session-$sessionId.zip"
}

internal suspend fun DemoClientState.setArchived(sessionId: String, archived: Boolean) = updateSession(sessionId) { it.copy(archived = archived) }

internal suspend fun DemoClientState.setPinned(sessionId: String, pinned: Boolean) = updateSession(sessionId) { it.copy(pinnedAt = if (pinned) now() else 0L) }

internal suspend fun DemoClientState.approvalState(sessionId: String?) = approvalBook.state(sessionId)

internal suspend fun DemoClientState.setApprovalMode(sessionId: String?, mode: ApprovalMode, scope: ApprovalScope) = approvalBook.set(sessionId, mode, scope)

internal suspend fun DemoClientState.deleteSession(sessionId: String) {
    runs.remove(sessionId)?.cancel()
    _sessions.update { list -> list.filterNot { it.id == sessionId } }
}

internal suspend fun DemoClientState.setSessionTier(sessionId: String, tier: PermissionTier) = updateSession(sessionId) { it.copy(tier = tier) }

internal suspend fun DemoClientState.setSessionPreset(sessionId: String, presetId: String) = updateSession(sessionId) { it.copy(presetId = presetId) }

internal suspend fun DemoClientState.searchWorkspaceFiles(workspaceId: String, query: String): List<String> =
    demoFiles.filter { it.contains(query, ignoreCase = true) }.take(8)

// ---------------- 运行 ----------------

internal suspend fun DemoClientState.send(sessionId: String, text: String, attachments: List<Attachment>, options: TurnOptions) {
    if (runs[sessionId]?.isActive == true) return
    val turnId = nid("turn")
    turnIds[sessionId] = turnId
    val n = (turnCount[sessionId] ?: 0) + 1
    turnCount[sessionId] = n
    val session = _sessions.value.firstOrNull { it.id == sessionId }
    if (n == 1 && session != null && session.title == "新会话") {
        renameSession(sessionId, text.trim().lineSequence().first().take(20).ifBlank { "新会话" })
    }
    updateSession(sessionId) { it.copy(running = true, updatedAt = now()) }
    val job = scope.launch {
        val started = now()
        emit(HarnessEvent.TurnStarted(sessionId, turnId))
        if (n == 1) {
            emit(HarnessEvent.SystemPrompt(sessionId, nid("sys"), "preset=${options.presetId}\npermission=${options.tier.key}\n你是 Hoshino Harness 中的编码 Agent……"))
            emit(HarnessEvent.ContextInjected(sessionId, nid("ctx"), "AGENTS.md", "# 项目约定\n- 使用 Kotlin + Compose\n- 提交前运行 ./gradlew check"))
        }
        emit(HarnessEvent.UserMessage(sessionId, nid("u"), text, attachments))
        val cmd = text.trim()
        when {
            cmd.startsWith("/goal") -> goalTurn(sessionId, cmd.removePrefix("/goal").trim())
            cmd.startsWith("/plan") -> planTurn(sessionId, cmd.removePrefix("/plan").trim())
            cmd.startsWith("/compact") -> compactTurn(sessionId)
            cmd.startsWith("/schedule") -> scheduleTurn(sessionId, cmd.removePrefix("/schedule").trim())
            n == 1 -> fullDemoTurn(sessionId, text, options)
            else -> shortTurn(sessionId, text, options)
        }
        val dur = now() - started
        emit(HarnessEvent.UsageReported(sessionId, turnId, Usage(8_000 + n * 2_100, 900 + n * 120, 5_200 * n, 640, dur)))
        emit(
            HarnessEvent.ContextUsageChanged(
                sessionId,
                ContextUsage(
                    usedTokens = (14_000 + n * 9_500).coerceAtMost(128_000),
                    limitTokens = 128_000,
                    breakdown = listOf(
                        "系统提示" to 3_200, "工具定义" to 5_400,
                        "消息" to 4_000 + n * 7_000, "文件与结果" to 1_400 + n * 2_500,
                    ),
                ),
            ),
        )
        emit(HarnessEvent.TurnFinished(sessionId, turnId, cancelled = false))
        updateSession(sessionId) { it.copy(running = false, updatedAt = now()) }
    }
    runs[sessionId] = job
}

internal suspend fun DemoClientState.steer(sessionId: String, text: String) {
    emit(HarnessEvent.UserMessage(sessionId, nid("u"), text, emptyList(), steer = true))
    emit(HarnessEvent.ContextInjected(sessionId, nid("ctx"), "steer", text))
}

internal suspend fun DemoClientState.stop(sessionId: String) {
    val job = runs.remove(sessionId) ?: return
    if (!job.isActive) return
    job.cancel()
    emit(HarnessEvent.TurnFinished(sessionId, turnIds[sessionId] ?: "turn", cancelled = true))
    updateSession(sessionId) { it.copy(running = false) }
}

internal suspend fun DemoClientState.respondApproval(sessionId: String, approvalId: String, decision: ApprovalDecision) {
    if (decision == ApprovalDecision.AllowSession) sessionAllowAll[sessionId] = true
    emit(HarnessEvent.ApprovalResolved(sessionId, approvalId, decision))
    approvals.remove(approvalId)?.complete(decision)
}

internal suspend fun DemoClientState.answerQuestion(sessionId: String, questionId: String, answer: String) {
    emit(HarnessEvent.QuestionAnswered(sessionId, questionId, answer))
    questions.remove(questionId)?.complete(answer)
}

internal suspend fun DemoClientState.resolveDiff(sessionId: String, diffId: String, accept: Boolean) {
    emit(HarnessEvent.DiffResolved(sessionId, diffId, if (accept) DiffState.Accepted else DiffState.Reverted))
}

internal suspend fun DemoClientState.compact(sessionId: String) {
    emit(HarnessEvent.Notice(sessionId, nid("n"), "上下文已压缩：保留摘要与最近 6 轮"))
    emit(
        HarnessEvent.ContextUsageChanged(
            sessionId,
            ContextUsage(11_800, 128_000, listOf("系统提示" to 3_200, "工具定义" to 5_400, "摘要" to 2_100, "消息" to 1_100)),
        ),
    )
}
