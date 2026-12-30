package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update

internal suspend fun DemoClientState.diff(sessionId: String) {
    val tid = nid("tool")
    emit(HarnessEvent.ToolCallStarted(sessionId, tid, "str_replace_editor", "app/src/main/res/values/strings.xml", "{\n  \"command\": \"str_replace\",\n  \"path\": \"app/src/main/res/values/strings.xml\",\n  \"old_str\": \"新对话\",\n  \"new_str\": \"新会话\"\n}", ToolKind.Edit))
    delay(400)
    emit(HarnessEvent.ToolCallOutput(sessionId, tid, "已修改 1 处"))
    emit(HarnessEvent.ToolCallFinished(sessionId, tid, ToolStatus.Success))
    emit(
        HarnessEvent.FileDiff(
            sessionId, nid("diff"), "app/src/main/res/values/strings.xml",
            listOf(
                DiffLine(DiffLineType.Hunk, "@@ -12,6 +12,7 @@"),
                DiffLine(DiffLineType.Context, "    <string name=\"app_name\">Hoshino Harness</string>", 12, 12),
                DiffLine(DiffLineType.Remove, "    <string name=\"new_chat\">新对话</string>", 13, null),
                DiffLine(DiffLineType.Add, "    <string name=\"new_chat\">新会话</string>", null, 13),
                DiffLine(DiffLineType.Add, "    <string name=\"hero_title\">今天想完成什么？</string>", null, 14),
                DiffLine(DiffLineType.Context, "    <string name=\"settings\">设置</string>", 14, 15),
            ),
        ),
    )
}

internal suspend fun DemoClientState.shortTurn(sessionId: String, text: String, o: TurnOptions) {
    think(sessionId, "这是后续追问，结合上文直接处理。")
    tool(sessionId, "file_search", "\"${text.take(12)}\"", "{\n  \"query\": \"${text.take(12)}\"\n}", "找到 2 个相关位置")
    if (o.planMode) todos(sessionId, nid("todo"), 1)
    stream(sessionId, nid("a"), "好的。我已根据「${text.take(20)}」更新了实现。\n\n- 改动集中在 `core/` 目录\n- 未引入新依赖\n\n需要我再跑一遍检查吗？", thinking = false)
}

internal suspend fun DemoClientState.goalTurn(sessionId: String, title: String) {
    think(sessionId, "设定一个长期目标，并拆成可跟踪的里程碑。")
    val g = Goal(nid("g"), title.ifBlank { "持续改进项目质量" }, "Agent 会在后续会话中持续推进并汇报进度", GoalStatus.Active, 0f, now())
    _goals.update { listOf(g) + it }
    emit(HarnessEvent.GoalUpdated(sessionId, nid("goal"), g))
    stream(sessionId, nid("a"), "已设定长期目标 **${g.title}**。可在侧栏「长期目标」中暂停或编辑。", thinking = false)
}

internal suspend fun DemoClientState.planTurn(sessionId: String, task: String) {
    think(sessionId, "规划协作模式：先给出计划，等待确认后再执行。")
    val id = nid("todo")
    emit(
        HarnessEvent.TodosUpdated(
            sessionId, id, "计划草案",
            listOf("明确目标与验收标准", "调研现有实现", "拆分任务并估时", "实施", "验证与回顾").mapIndexed { i, t -> TodoItem("p$i", t, false, i == 0) },
        ),
    )
    stream(sessionId, nid("a"), "以上是「${task.ifBlank { "当前任务" }}」的计划草案。确认后我再开始执行，也可以直接修改条目。", thinking = false)
}

internal suspend fun DemoClientState.compactTurn(sessionId: String) {
    compact(sessionId)
    stream(sessionId, nid("a"), "上下文已压缩，后续对话会基于摘要继续。", thinking = false)
}

internal suspend fun DemoClientState.scheduleTurn(sessionId: String, what: String) {
    val s = Schedule(nid("schd"), what.ifBlank { "每日摘要" }, what.ifBlank { "汇总昨天的会话与待办" }, Repeat.Daily, "每天 09:00", "Asia/Shanghai", now() + 3_600_000L, true)
    _schedules.update { listOf(s) + it }
    emit(HarnessEvent.ScheduleCreated(sessionId, nid("sch"), s))
    stream(sessionId, nid("a"), "已创建定时任务 **${s.title}**。", thinking = false)
}
