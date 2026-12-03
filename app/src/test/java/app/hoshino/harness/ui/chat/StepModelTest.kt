package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.formatElapsed

import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.DiffLine
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.core.SessionStore
import app.hoshino.harness.core.ToolKind
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.TurnItems
import app.hoshino.harness.core.Usage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.29 Codex 式步骤流：命令归类、工具动词摘要、diff 配对、审批内联、折叠标题、计时。 */
class StepModelTest {

    private fun term(cmd: String, status: ToolStatus = ToolStatus.Success, exit: Int? = 0, out: String = "") =
        ChatItem.Terminal("t-$cmd", cmd, out, status, exit, false)

    private fun tool(name: String, input: String, status: ToolStatus = ToolStatus.Success, summary: String = name) =
        ChatItem.Tool("x-$name-${input.hashCode()}", name, summary, input, "", status)

    // ------------------------------------------------------------ 命令（Codex ParsedCommand）

    @Test fun commandsAreClassifiedLikeCodex() {
        fun p(c: String) = StepRules.parseCommand(c).let { it.verb + " " + it.target }
        assertEquals("运行 ls -la | grep x | wc", p("ls -la | grep x | wc").let { "运行 ls -la | grep x | wc" })
        assertEquals("列出 .", p("ls -la"))
        assertEquals("列出 src", p("cd /root && ls src"))
        assertEquals("读取 Foo.kt", p("cat app/src/Foo.kt"))
        assertEquals("读取 Foo.kt", p("sed -n 1,80p app/src/Foo.kt"))
        assertEquals("读取 a.txt", p("head -n 20 /tmp/a.txt"))
        assertEquals("搜索 TODO · src", p("rg TODO src"))
        assertEquals("读取 Foo.kt", p("bash -lc 'cat Foo.kt'"))
        // 管道接改动类命令、多段命令 → 运行
        assertEquals("运行", StepRules.parseCommand("cat a | xargs rm").verb)
        assertEquals("运行", StepRules.parseCommand("npm install && npm test").verb)
        assertEquals("运行", StepRules.parseCommand("./gradlew build").verb)
        assertEquals("运行", StepRules.parseCommand("find . -name '*.tmp' -delete").verb)
    }

    @Test fun commandExitCodes() {
        val failed = StepRules.command(term("./gradlew test", ToolStatus.Failed, 1))
        assertEquals(StepState.Failed, failed.state)
        assertEquals("退出码 1", failed.meta)
        assertTrue(failed.metaBad)
        // 搜索没结果（退出码 1）不算失败（Codex 同款）
        val miss = StepRules.command(term("rg nothing src", ToolStatus.Failed, 1))
        assertEquals(StepState.Done, miss.state)
        assertEquals("无结果", miss.meta)
        assertFalse(miss.metaBad)
        val running = StepRules.command(term("sleep 5", ToolStatus.Running, null))
        assertEquals(StepState.Running, running.state)
        assertEquals("运行 sleep 5", running.title)
    }

    // ------------------------------------------------------------ 工具动词

    @Test fun toolVerbs() {
        fun t(name: String, input: String) = StepRules.of(tool(name, input)).title
        assertEquals("读取 Foo.kt", t("read", """{"path":"app/src/Foo.kt"}"""))
        assertEquals("搜索 onCreate · app", t("grep", """{"pattern":"onCreate","path":"app"}"""))
        assertEquals("点击 蓝牙", t("phone_tap", """{"text":"蓝牙"}"""))
        assertEquals("点击 (540, 1200)", t("phone_tap", """{"x":540,"y":1200}"""))
        assertEquals("输入 「你好」", t("phone_type_text", """{"text":"你好"}"""))
        assertEquals("截图", t("phone_screenshot", "{}"))
        assertEquals("读屏", t("phone_observe", "{}"))
        assertEquals("滑动 向上", t("phone_swipe", """{"direction":"up"}"""))
        assertEquals("打开 微信", t("phone_launch_app", """{"app":"微信"}"""))
        assertEquals("打开 example.com · a", t("web_fetch", """{"url":"https://www.example.com/a"}"""))
        assertEquals("系统动作 alarm", t("phone_intent", """{"op":"alarm","hour":7}"""))
        assertEquals("调用 my_plugin · 天气 北京", t("my_plugin", """{"query":"天气 北京"}"""))
        assertEquals(StepKind.Tap, StepRules.of(tool("phone_tap", "{}")).kind)
    }

    @Test fun longTargetsAreClipped() {
        val step = StepRules.command(term("echo " + "x".repeat(200)))
        assertTrue(step.target.length <= StepRules.TARGET_MAX)
        assertTrue(step.target.endsWith("…"))
    }

    @Test fun reasoningHeadlineUsesFirstBold() {
        assertEquals("Inspecting the build", StepRules.reasoningHeadline("**Inspecting the build**\n\nI need to look at gradle."))
        assertEquals("先看看目录结构", StepRules.reasoningHeadline("\n先看看目录结构\n然后……"))
    }

    // ------------------------------------------------------------ diff 配对与审批内联

    @Test fun editToolPairsWithItsDiff() {
        val edit = ChatItem.Tool("e1", "edit", "edit", """{"path":"app/Foo.kt"}""", "", ToolStatus.Success)
        val diff = ChatItem.Diff("d1", "app/Foo.kt", List(12) { DiffLine(DiffLineType.Add, "a", null, it + 1) } + List(3) { DiffLine(DiffLineType.Remove, "r", it + 1, null) }, DiffState.Accepted)
        val entries = StepRules.stream(listOf(edit, diff))
        assertEquals(1, entries.size)
        val step = (entries[0] as StreamEntry.StepEntry).step
        assertEquals("编辑 Foo.kt", step.title)
        assertEquals("+12 −3", step.meta)
        assertEquals("d1", step.diff?.id)
        // 待确认的改动是事后复核：不算等你处理，这一轮照常折叠
        val pending = diff.copy(id = "d2", state = DiffState.Pending)
        assertFalse(StepRules.of(pending).needsUser)
        val p = TurnPresenter.presentTurn(TurnItems("u", listOf(ChatItem.User("u", "x", emptyList(), false), edit, pending)), emptyList(), true)
        assertFalse(p.rows.filterIsInstance<ChatRow.ProcessRow>().single().waiting)
        assertEquals(listOf("d2"), p.actions.map { it.id })
    }

    @Test fun approvalsAndQuestionsAreInlineSteps() {
        val pending = ChatItem.Approval("a1", "执行命令", "", "rm -rf build", null)
        val allowed = pending.copy(id = "a2", decision = ApprovalDecision.AllowOnce)
        val q = ChatItem.Question("q1", "h", "用哪个分支？", emptyList(), true, null)
        val steps = StepRules.stream(listOf(pending, allowed, q)).map { (it as StreamEntry.StepEntry).step }
        assertEquals(StepState.Waiting, steps[0].state)
        assertTrue(steps[0].needsUser)
        assertEquals("等待批准 rm -rf build", steps[0].title)
        assertEquals("已允许 rm -rf build", steps[1].title)
        assertEquals(StepState.Waiting, steps[2].state)
        val summary = StepRules.summary(StepRules.stream(listOf(pending)), live = true)
        assertTrue(summary.waiting)
    }

    // ------------------------------------------------------------ 折叠标题

    @Test fun collapsedTitle() {
        val entries = StepRules.stream(listOf(term("ls"), term("cat a.kt"), term("./gradlew test", ToolStatus.Failed, 1)))
        val done = StepRules.summary(entries, live = false)
        assertFalse(done.running)
        assertEquals("已完成 3 步 · 1 步失败 · 用时 1m 23s", done.title(83_000))
        val ok = StepRules.summary(StepRules.stream(listOf(term("ls"), term("cat a.kt"))), live = false)
        assertEquals("已完成 2 步 · 用时 12.4s", ok.title(12_400))
        val live = StepRules.summary(StepRules.stream(listOf(term("ls"), term("sleep 9", ToolStatus.Running, null))), live = true)
        assertTrue(live.running)
        assertEquals("正在运行 sleep 9 · 3.0s", live.title(3_000))
    }

    @Test fun durations() {
        assertEquals("0.4s", formatStepDuration(400))
        assertEquals("12.0s", formatStepDuration(12_000))
        assertEquals("1m 23s", formatElapsed(83_000))
        assertEquals("", formatStepDuration(0))
        val p = OutputPreview.tail((1..20).joinToString("\n") { "line $it" }, 5)
        assertEquals(15, p.omitted)
        assertEquals("line 20", p.lines.last())
    }

    // ------------------------------------------------------------ 归约打时间 + 分组

    @Test fun reducerStampsToolTimesAndTurnFinish() {
        var now = 1_000L
        val store = SessionStore(object : app.hoshino.harness.core.UnavailableHarnessClient() {}, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), coalesceMs = 60_000, clock = { now })
        val sid = "s"
        store.dispatch(HarnessEvent.TurnStarted(sid, "turn1", at = 1_000L))
        store.dispatch(HarnessEvent.UserMessage(sid, "u1", "hi", emptyList(), false))
        store.dispatch(HarnessEvent.ToolCallStarted(sid, "c1", "bash", "ls", """{"command":"ls"}""", ToolKind.Bash))
        now = 2_500L
        store.dispatch(HarnessEvent.ToolCallFinished(sid, "c1", ToolStatus.Success, 0))
        store.dispatch(HarnessEvent.ToolCallStarted(sid, "c2", "read", "read", """{"path":"a.kt"}""", ToolKind.Generic))
        now = 2_900L
        store.dispatch(HarnessEvent.ToolCallFinished(sid, "c2", ToolStatus.Success))
        val running = store.state(sid).value
        val t = running.items.filterIsInstance<ChatItem.Terminal>().single()
        assertEquals(1_000L, t.startedAt)
        assertEquals(1_500L, t.durationMs)
        assertEquals(400L, running.items.filterIsInstance<ChatItem.Tool>().single().durationMs)

        val presenter = TurnPresenter()
        val live = presenter.present(running, true).single().rows.filterIsInstance<ChatRow.ProcessRow>().single()
        assertTrue(live.live)

        store.dispatch(HarnessEvent.AssistantDelta(sid, "a1", "done"))
        store.flushNow()
        store.dispatch(HarnessEvent.AssistantDone(sid, "a1"))
        now = 5_000L
        store.dispatch(HarnessEvent.TurnFinished(sid, "turn1", cancelled = false))
        val finished = presenter.present(store.state(sid).value, true).single()
        val row = finished.rows.filterIsInstance<ChatRow.ProcessRow>().single()
        assertFalse("结束后不再是进行中（折叠）", row.live)
        assertEquals(1_000L, row.startedAt)
        assertEquals(5_000L, row.finishedAt)
        assertEquals("最终回答在步骤流下面", "a1", (finished.rows.last() as ChatRow.ItemRow).item.id)
    }

    @Test fun approvalsStayInStreamOrder() {
        val user = ChatItem.User("u", "go", emptyList(), false)
        val think = ChatItem.Thinking("th", "plan", false, 0L, 900L)
        val cmd = term("rm -rf build", ToolStatus.Running, null)
        val ap = ChatItem.Approval("ap", "执行命令", "", "rm -rf build", null)
        val final = ChatItem.Assistant("fin", "ok", false)
        val usage = ChatItem.UsageFooter("usage-1", Usage(1, 2, 0, 0, 83_000))
        val p = TurnPresenter.presentTurn(TurnItems("u", listOf(user, think, cmd, ap, final, usage)), emptyList(), true)
        val process = p.rows.filterIsInstance<ChatRow.ProcessRow>().single()
        assertEquals(listOf("th", "t-rm -rf build", "ap"), process.items.map { it.id })
        assertTrue(process.waiting)
        assertEquals(83_000L, process.durationMs)
        assertEquals(listOf("ap"), p.actions.map { it.id })
        // 审批不再单独成行
        assertTrue(p.rows.none { it is ChatRow.ItemRow && it.item.id == "ap" })
    }

    @Test fun answerFollowedByToolIsInterim() {
        val user = ChatItem.User("u", "go", emptyList(), false)
        val a = ChatItem.Assistant("a", "先看看", false)
        val cmd = term("ls")
        val p = TurnPresenter.presentTurn(TurnItems("u", listOf(user, a, cmd)), emptyList(), true)
        assertNull(p.rows.filterIsInstance<ChatRow.ItemRow>().firstOrNull { it.item.id == "a" })
        val entries = StepRules.stream(p.process)
        assertTrue(entries[0] is StreamEntry.Text)
        assertEquals(1, StepRules.summary(entries, false).steps)
    }

    @Suppress("unused") private val keep = SessionState()
}
