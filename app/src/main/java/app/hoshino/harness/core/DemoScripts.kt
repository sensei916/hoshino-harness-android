package app.hoshino.harness.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

// ---------------- 演示脚本 ----------------

internal suspend fun DemoClientState.stream(sessionId: String, id: String, text: String, thinking: Boolean, chunk: Int = 4, pause: Long = 22) {
    var i = 0
    while (i < text.length) {
        val end = (i + chunk).coerceAtMost(text.length)
        val delta = text.substring(i, end)
        emit(if (thinking) HarnessEvent.ThinkingDelta(sessionId, id, delta) else HarnessEvent.AssistantDelta(sessionId, id, delta))
        i = end
        delay(pause)
    }
    if (!thinking) emit(HarnessEvent.AssistantDone(sessionId, id))
}

internal suspend fun DemoClientState.think(sessionId: String, text: String) {
    val id = nid("think")
    val t0 = now()
    stream(sessionId, id, text, thinking = true, chunk = 3, pause = 45)
    emit(HarnessEvent.ThinkingDone(sessionId, id, now() - t0))
}

internal suspend fun DemoClientState.tool(sessionId: String, name: String, summary: String, input: String, output: String, status: ToolStatus = ToolStatus.Success) {
    val id = nid("tool")
    emit(HarnessEvent.ToolCallStarted(sessionId, id, name, summary, input, ToolKind.Generic))
    delay(700)
    if (output.isNotEmpty()) emit(HarnessEvent.ToolCallOutput(sessionId, id, output))
    emit(HarnessEvent.ToolCallFinished(sessionId, id, status))
}

private suspend fun DemoClientState.bash(sessionId: String, command: String, outputLines: List<String>, auto: Boolean, exit: Int = 0) {
    val id = nid("bash")
    emit(HarnessEvent.ToolCallStarted(sessionId, id, "bash", command, "{\"command\": \"$command\"}", ToolKind.Bash, autoApproved = auto))
    for (l in outputLines) {
        delay(140)
        emit(HarnessEvent.ToolCallOutput(sessionId, id, l + "\n"))
    }
    emit(HarnessEvent.ToolCallFinished(sessionId, id, if (exit == 0) ToolStatus.Success else ToolStatus.Failed, exit))
}

private suspend fun DemoClientState.requestApproval(sessionId: String, title: String, detail: String, command: String): ApprovalDecision {
    if (sessionAllowAll[sessionId] == true) return ApprovalDecision.AllowSession
    val id = nid("appr")
    val d = CompletableDeferred<ApprovalDecision>()
    approvals[id] = d
    emit(HarnessEvent.ApprovalRequested(sessionId, id, title, detail, command))
    return d.await()
}

internal suspend fun DemoClientState.todos(sessionId: String, id: String, done: Int) {
    emit(
        HarnessEvent.TodosUpdated(
            sessionId, id, "执行计划",
            planItems.mapIndexed { i, t -> TodoItem("td$i", t, done = i < done, active = i == done) },
        ),
    )
}

    internal suspend fun DemoClientState.fullDemoTurn(sessionId: String, text: String, o: TurnOptions) {
        think(sessionId, "用户的需求是「${text.take(24)}」。先读一下项目结构和约定文件，确认构建方式，然后列一个可执行的计划，改动前先征求确认。")
        val todoId = nid("todo")
        todos(sessionId, todoId, 0)
        delay(300)
        tool(
            sessionId, "read_file", "AGENTS.md",
            "{\n  \"path\": \"AGENTS.md\",\n  \"offset\": 0,\n  \"limit\": 200\n}",
            "# 项目约定\n- Kotlin 2.x + Jetpack Compose\n- 提交前运行 ./gradlew check\n- UI 文案使用简体中文",
        )
        todos(sessionId, todoId, 1)
        tool(
            sessionId, "grep", "\"HarnessClient\" in app/src",
            "{\n  \"pattern\": \"HarnessClient\",\n  \"path\": \"app/src\",\n  \"glob\": \"*.kt\"\n}",
            "app/src/main/java/app/hoshino/harness/core/HarnessClient.kt:16\napp/src/main/java/app/hoshino/harness/core/FakeHarnessClient.kt:23",
        )
        val full = o.tier == PermissionTier.FullAccess
        bash(
            sessionId, "ls -la app/src/main",
            listOf(
                "total 24", "drwxr-xr-x  5 u0_a321 u0_a321 4096 10-23 21:40 .",
                "-rw-r--r--  1 u0_a321 u0_a321 1874 10-23 21:40 AndroidManifest.xml",
                "drwxr-xr-x  3 u0_a321 u0_a321 4096 10-23 21:40 java", "drwxr-xr-x 14 u0_a321 u0_a321 4096 10-23 21:40 res",
            ),
            auto = full,
        )
        todos(sessionId, todoId, 2)

        // 写操作：按权限档走不同分支
        val riskyCmd = "./gradlew clean :app:assembleDebug"
        when (o.tier) {
            PermissionTier.ReadOnly -> {
                val id = nid("tool")
                emit(HarnessEvent.ToolCallStarted(sessionId, id, "str_replace_editor", "app/src/main/res/values/strings.xml", "{\n  \"command\": \"str_replace\",\n  \"path\": \"app/src/main/res/values/strings.xml\"\n}", ToolKind.Edit))
                delay(300)
                emit(HarnessEvent.ToolCallOutput(sessionId, id, "只读模式：写操作已被拒绝"))
                emit(HarnessEvent.ToolCallFinished(sessionId, id, ToolStatus.Denied))
            }
            PermissionTier.WorkspaceWrite -> {
                val d = requestApproval(sessionId, "运行构建命令", "将清理并重新构建 Debug 包，会删除 build/ 目录。", riskyCmd)
                if (d == ApprovalDecision.Deny) {
                    val id = nid("bash")
                    emit(HarnessEvent.ToolCallStarted(sessionId, id, "bash", riskyCmd, "{\"command\": \"$riskyCmd\"}", ToolKind.Bash))
                    emit(HarnessEvent.ToolCallFinished(sessionId, id, ToolStatus.Denied))
                } else {
                    bash(sessionId, riskyCmd, listOf("> Task :app:clean", "> Task :app:compileDebugKotlin", "> Task :app:assembleDebug", "", "BUILD SUCCESSFUL in 41s"), auto = false)
                }
                diff(sessionId)
            }
            PermissionTier.FullAccess -> {
                bash(sessionId, riskyCmd, listOf("> Task :app:clean", "> Task :app:compileDebugKotlin", "> Task :app:assembleDebug", "", "BUILD SUCCESSFUL in 39s"), auto = true)
                diff(sessionId)
            }
        }

        // 子代理 / workflow
        val wfId = nid("wf")
        val names = listOf("explorer" to "梳理模块依赖", "reviewer" to "审查改动风险", "tester" to "生成测试用例")
        for (step in 0..4) {
            val tasks = names.mapIndexed { i, (agent, title) ->
                val p = ((step - i * 0.6f) / 3f).coerceIn(0f, 1f)
                val st = when {
                    p >= 1f -> TaskStatus.Done
                    p > 0f -> TaskStatus.Running
                    else -> TaskStatus.Pending
                }
                SubTask(
                    "sub$i", title, agent, st, p,
                    log = listOf("启动子代理 $agent", "读取 6 个文件", if (st == TaskStatus.Done) "完成：输出 3 条结论" else "进行中…"),
                )
            }
            emit(HarnessEvent.SubagentsUpdated(sessionId, wfId, "Workflow · 并行子任务", true, tasks))
            delay(650)
        }
        todos(sessionId, todoId, 3)

        // ask_user_question
        val qid = nid("q")
        val answer = CompletableDeferred<String>()
        questions[qid] = answer
        emit(
            HarnessEvent.QuestionAsked(
                sessionId, qid, "验证方式", "改动已完成，接下来如何验证？",
                listOf(
                    QuestionOption("a", "运行单元测试", "./gradlew testDebugUnitTest，约 1 分钟", recommended = true),
                    QuestionOption("b", "只做静态检查", "lint + detekt"),
                    QuestionOption("c", "跳过验证", "直接总结"),
                ),
                allowFreeText = true,
            ),
        )
        val picked = answer.await()
        think(sessionId, "用户选择：$picked。按此执行并收尾。")
        todos(sessionId, todoId, 5)

        emit(
            HarnessEvent.GoalUpdated(
                sessionId, nid("goal"),
                Goal(nid("g"), "完成 Hoshino Harness M0 联调", "UI 与 dsh bridge 打通，跑通一次完整会话", GoalStatus.Active, 0.35f, now()),
            ),
        )
        emit(
            HarnessEvent.ScheduleCreated(
                sessionId, nid("sch"),
                Schedule(nid("schd"), "每日构建巡检", "每天检查依赖更新并跑一次构建", Repeat.Daily, "每天 09:00", "Asia/Shanghai", now() + 36_000_000L, true),
            ),
        )
        val md = """
## 已完成

按计划处理了「${text.take(18)}」，要点如下：

1. **结构确认**：读取 `AGENTS.md`，构建命令为 `./gradlew check`
2. **实现修改**：更新了 `strings.xml` 中的文案，并补充深色主题
3. **验证**：$picked

```kotlin
val client: HarnessClient = FakeHarnessClient()
client.send(sessionId, "你好", emptyList(), options)
```

| 项目 | 状态 |
|---|---|
| 构建 | 通过 |
| 子代理 | 3/3 完成 |
| 定时巡检 | 已创建 |

如需继续，可以直接说下一步，或用 `/goal` 设定长期目标。
""".trimIndent()
        stream(sessionId, nid("a"), md, thinking = false)
    }
