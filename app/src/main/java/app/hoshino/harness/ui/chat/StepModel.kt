package app.hoshino.harness.ui.chat

import androidx.compose.runtime.Immutable
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.ui.components.conversationLink
import app.hoshino.harness.ui.components.conversationLinks
import app.hoshino.harness.ui.components.middleEllipsis
import org.json.JSONObject
import java.util.Locale

/**
 * m2.29 Codex 式步骤流的纯模型（无 Compose 依赖，单测见 StepModelTest）。
 *
 * 对照 openai/codex `codex-rs/tui`：
 * - exec_cell/render.rs：命令先按 `ParsedCommand` 归类——读文件（Read）/ 列目录（ListFiles）/ 搜索（Search）/ 其他（Run），
 *   标题是动词 + 对象（「Ran ls -la」「Read Foo.kt」「Searched for x in src」），非零退出码在行尾标「(exit N)」，
 *   但搜索命令退出码 1 = 没搜到，不算失败；输出只预览头尾几行，中间「… +N lines」。
 * - history_cell/patches.rs：改文件 = 「Edited path (+N -M)」，展开看 diff。
 * - history_cell/mcp.rs：插件工具 = 「Calling / Called 工具名」。
 * - 一轮结束后折叠成一行「Worked for 1m 23s」，最终回答以正文呈现在下面。
 *
 * 这里把一轮里过程条目（思考、工具、终端、diff、审批、提问、计划、子代理…）变成一行一步的 [Step]，
 * 中间回复与提示是不计步数的 [StreamEntry.Text] / [StreamEntry.Note]。
 */
enum class StepKind { Think, Screen, Tap, Type, Command, Read, Edit, Search, List, Web, Tool, Agents, Plan, Approval, Question, Card }

enum class StepState { Running, Done, Failed, Waiting, Denied }

@Immutable
data class Step(
    val id: String,
    val kind: StepKind,
    /** 动词：「运行」「读取」「编辑」「点击」「思考」…… */
    val verb: String,
    /** 对象：命令、文件名、按钮文字、搜索词……可空。 */
    val target: String,
    val state: StepState,
    val startedAt: Long = 0L,
    val durationMs: Long = 0L,
    /** 行尾附注：「+12 −3」「退出码 1」「已允许」。 */
    val meta: String = "",
    /** 附注是否算坏消息（红色）。 */
    val metaBad: Boolean = false,
    val item: ChatItem,
    /** 与编辑工具配对的 diff（展开看改了什么；待确认时在行内接受/撤销）。 */
    val diff: ChatItem.Diff? = null,
) {
    val title: String get() = if (target.isEmpty()) verb else "$verb $target"
    /** 需要用户处理：行内常驻展开，不受折叠影响。 */
    val needsUser: Boolean get() = state == StepState.Waiting
}

@Immutable
sealed interface StreamEntry {
    val key: String
    @Immutable data class StepEntry(val step: Step) : StreamEntry { override val key get() = step.id }
    /** 两步之间的中间回复（正文小一号，不计步数）。 */
    @Immutable data class Text(val item: ChatItem.Assistant) : StreamEntry { override val key get() = item.id }
    /** 系统提示（「已停止本轮运行」等），不计步数。 */
    @Immutable data class Note(val item: ChatItem.Notice) : StreamEntry { override val key get() = item.id }
}

/** 一轮步骤流的头部摘要：进行中「正在 读取 Foo.kt · 3 步 · 12s」，结束后「已完成 N 步 · 用时 1m 23s」。 */
@Immutable
data class StreamSummary(
    val steps: Int,
    val failed: Int,
    val running: Boolean,
    val waiting: Boolean,
    val stopped: Boolean,
    val current: String,
    val autoApproved: Int,
) {
    fun title(durationMs: Long): String {
        val time = formatStepDuration(durationMs)
        // 不足 1 秒（或回放的旧会话没有时间）就不写「用时」，免得出现「用时 0s」。
        val used = if (durationMs >= 100) " · 用时 $time" else ""
        return when {
            waiting -> "等待你处理 · 已完成 ${(steps - 1).coerceAtLeast(0)} 步"
            running -> current.ifEmpty { "正在处理" }.let { if (time.isEmpty()) it else "$it · $time" }
            stopped -> "已停止 · $steps 步$used"
            failed > 0 -> "已完成 $steps 步 · $failed 步失败$used"
            else -> "已完成 $steps 步$used"
        }
    }
}

object StepRules {
    const val TARGET_MAX = 56

    // ------------------------------------------------------------ 构建

    fun stream(items: List<ChatItem>): List<StreamEntry> {
        val diffs = items.filterIsInstance<ChatItem.Diff>()
        val paired = pairDiffs(items, diffs)
        val used = paired.values.mapTo(HashSet()) { it.id }
        // m2.32：Ultra 子代理组（id = "ultra:" + subagent_batch 的步骤 id）取代那一步工具调用。
        val ultraGroups = items.mapNotNullTo(HashSet()) { (it as? ChatItem.Subagents)?.id?.takeIf { id -> id.startsWith(app.hoshino.harness.core.UltraProgress.PREFIX) } }
        val out = ArrayList<StreamEntry>(items.size)
        for (item in items) {
            if (item is ChatItem.Tool && item.name == "subagent_batch" && app.hoshino.harness.core.UltraProgress.PREFIX + item.id in ultraGroups) continue
            when (item) {
                is ChatItem.User, is ChatItem.UsageFooter -> Unit
                is ChatItem.Assistant -> if (!item.content.isBlankText() || item.streaming) out.add(StreamEntry.Text(item))
                is ChatItem.Notice -> out.add(StreamEntry.Note(item))
                is ChatItem.Diff -> if (item.id !in used) out.add(StreamEntry.StepEntry(of(item)))
                else -> out.add(StreamEntry.StepEntry(of(item, paired[item.id])))
            }
        }
        return out
    }

    fun summary(entries: List<StreamEntry>, live: Boolean): StreamSummary {
        val steps = entries.mapNotNull { (it as? StreamEntry.StepEntry)?.step }
        val running = live || steps.any { it.state == StepState.Running }
        val current = steps.lastOrNull { it.state == StepState.Running } ?: if (running) steps.lastOrNull() else null
        return StreamSummary(
            steps = steps.size,
            failed = steps.count { it.state == StepState.Failed },
            running = running,
            waiting = steps.any { it.needsUser },
            stopped = entries.any { it is StreamEntry.Note && it.item.id.startsWith("stop-") },
            current = current?.let { if (it.state == StepState.Running) "正在${it.title}" else "" }?.let { middleEllipsis(it, TARGET_MAX) }.orEmpty(),
            autoApproved = steps.count { it.item is ChatItem.Tool && (it.item as ChatItem.Tool).autoApproved || it.item is ChatItem.Terminal && (it.item as ChatItem.Terminal).autoApproved },
        )
    }

    /** 编辑类工具与其后第一个路径吻合的 diff 配成一步（工具 id → diff）。 */
    private fun pairDiffs(items: List<ChatItem>, diffs: List<ChatItem.Diff>): Map<String, ChatItem.Diff> {
        if (diffs.isEmpty()) return emptyMap()
        val out = HashMap<String, ChatItem.Diff>()
        val taken = HashSet<String>()
        for ((i, item) in items.withIndex()) {
            if (item !is ChatItem.Tool || !isEditTool(item.name)) continue
            val path = arg(item.input, "path", "file_path", "file", "filename", "target_file")
            val base = path?.let(::basename)
            for (j in i + 1 until items.size) {
                val d = items[j] as? ChatItem.Diff ?: continue
                if (d.id in taken) continue
                if (base == null || basename(d.path) == base) { out[item.id] = d; taken.add(d.id); break }
            }
        }
        return out
    }

    fun of(item: ChatItem, diff: ChatItem.Diff? = null): Step = when (item) {
        is ChatItem.Thinking -> Step(
            item.id, StepKind.Think, "思考", reasoningHeadline(item.text),
            if (item.running) StepState.Running else StepState.Done, item.startedAt, item.durationMs, item = item,
        )
        is ChatItem.Terminal -> command(item)
        is ChatItem.Tool -> tool(item, diff)
        is ChatItem.Diff -> Step(
            // 改动已落盘，「接受 / 撤销」是事后复核、不阻塞 AI：不算「等你处理」，展开即见按钮。
            item.id, StepKind.Edit, "编辑", basename(item.path), StepState.Done,
            meta = diffMeta(item), item = item, diff = item,
        )
        is ChatItem.Approval -> {
            val target = approvalTarget(item)
            when (item.decision) {
                null -> Step(item.id, StepKind.Approval, "等待批准", target, StepState.Waiting, item = item)
                ApprovalDecision.Deny -> Step(item.id, StepKind.Approval, "已拒绝", target, StepState.Denied, item = item)
                ApprovalDecision.AllowSession -> Step(item.id, StepKind.Approval, "已允许", target, StepState.Done, meta = "本会话", item = item)
                ApprovalDecision.AllowOnce -> Step(item.id, StepKind.Approval, "已允许", target, StepState.Done, item = item)
            }
        }
        is ChatItem.Question -> Step(
            item.id, StepKind.Question, "提问", clip(item.question), if (item.answer == null) StepState.Waiting else StepState.Done,
            meta = item.answer?.let { "已回答：" + clip(it, 24) }.orEmpty(), item = item,
        )
        is ChatItem.Todos -> {
            val done = item.items.count { it.done }
            Step(item.id, StepKind.Plan, "更新计划", item.items.firstOrNull { it.active }?.text?.let(::clip) ?: clip(item.title), StepState.Done, meta = "$done/${item.items.size}", item = item)
        }
        is ChatItem.Subagents -> {
            val done = item.tasks.count { it.status == TaskStatus.Done }
            val running = item.tasks.any { it.status == TaskStatus.Running || it.status == TaskStatus.Pending }
            val failed = item.tasks.any { it.status == TaskStatus.Failed }
            val ultra = item.id.startsWith(app.hoshino.harness.core.UltraProgress.PREFIX)
            val started = item.tasks.filter { it.startedAt > 0 }.minOfOrNull { it.startedAt } ?: 0L
            val took = if (running) 0L else item.tasks.maxOfOrNull { it.startedAt + it.durationMs }?.let { end -> if (started > 0) end - started else 0L } ?: 0L
            if (ultra) Step(item.id, StepKind.Agents, "并行子代理", "Ultra · ${item.tasks.size} 个", if (running) StepState.Running else if (failed) StepState.Failed else StepState.Done, item.tasks.mapNotNull { it.elapsedStart }.minOrNull() ?: 0L, took.coerceAtLeast(0), meta = "$done/${item.tasks.size} 完成", metaBad = failed && !running, item = item)
            else Step(item.id, StepKind.Agents, if (item.workflow) "工作流" else "子代理", clip(item.title), if (running) StepState.Running else if (failed) StepState.Failed else StepState.Done, meta = "$done/${item.tasks.size}", item = item)
        }
        is ChatItem.GoalCard -> Step(item.id, StepKind.Card, "设定目标", clip(item.goal.title), StepState.Done, item = item)
        is ChatItem.ScheduleCard -> Step(item.id, StepKind.Card, "创建定时任务", clip(item.schedule.title), StepState.Done, item = item)
        else -> Step(item.id, StepKind.Tool, "事件", "", StepState.Done, item = item)
    }

    // ------------------------------------------------------------ 命令（Codex ParsedCommand 的中文版）

    private val READ_CMDS = setOf("cat", "head", "tail", "less", "more", "nl", "bat", "wc")
    private val LIST_CMDS = setOf("ls", "tree", "find", "fd", "du")
    private val SEARCH_CMDS = setOf("rg", "grep", "egrep", "ag", "ack")

    fun command(item: ChatItem.Terminal): Step {
        val state = when (item.status) {
            ToolStatus.Running -> StepState.Running
            ToolStatus.Success -> StepState.Done
            ToolStatus.Denied -> StepState.Denied
            ToolStatus.Failed -> StepState.Failed
        }
        val parsed = parseCommand(item.command)
        val code = item.exitCode
        // 搜索命令退出码 1 = 没搜到：如实标出但不算失败（Codex 同款）。
        val searchMiss = parsed.kind == StepKind.Search && code == 1
        val finalState = if (searchMiss && state == StepState.Failed) StepState.Done else state
        val meta = when {
            item.status == ToolStatus.Denied -> "已拒绝"
            code != null && code != 0 -> if (searchMiss) "无结果" else "退出码 $code"
            else -> ""
        }
        return Step(item.id, parsed.kind, parsed.verb, parsed.target, finalState, item.startedAt, item.durationMs, meta, metaBad = meta.isNotEmpty() && !searchMiss, item = item)
    }

    data class Parsed(val kind: StepKind, val verb: String, val target: String)

    /** `bash -lc "cd x && cat a.kt | head"` → 读取 a.kt；无法归类的就是「运行 <整条命令首行>」。 */
    fun parseCommand(raw: String): Parsed {
        val line = raw.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val script = stripShellWrapper(line)
        val multiline = raw.trim().lines().size > 1
        val segments = script.split("&&", ";").map { it.trim() }.filter { it.isNotEmpty() }
        // 去掉开头的 cd / export，只看真正干活的那一段；多段命令按 Codex 规则当作「运行」。
        val work = segments.dropWhile { it.startsWith("cd ") || it == "cd" || it.startsWith("export ") }
        val run = Parsed(StepKind.Command, "运行", clip(script.ifEmpty { line }))
        if (multiline || work.size != 1) return run
        val pipeline = work[0].split('|').map { it.trim() }
        val tokens = tokenize(pipeline[0])
        val cmd = tokens.firstOrNull()?.substringAfterLast('/') ?: return run
        val args = tokens.drop(1)
        val positional = args.filterNot { it.startsWith("-") }
        // 管道后面只允许 head/tail/wc/sort 这类「看一眼」的命令，否则算运行。
        if (pipeline.drop(1).any { tokenize(it).firstOrNull() !in setOf("head", "tail", "wc", "sort", "uniq", "less", "more") }) return run
        return when {
            cmd in READ_CMDS && positional.isNotEmpty() -> Parsed(StepKind.Read, "读取", clip(positional.filterNot { it.all(Char::isDigit) }.map(::basename).distinct().joinToString(", ")))
            cmd == "sed" && args.contains("-n") && positional.size >= 2 -> Parsed(StepKind.Read, "读取", clip(basename(positional.last())))
            cmd in LIST_CMDS && !args.contains("-exec") && !args.contains("-delete") ->
                Parsed(StepKind.List, "列出", clip(positional.firstOrNull { !it.startsWith("*") } ?: "."))
            cmd in SEARCH_CMDS && positional.isNotEmpty() -> {
                val query = positional[0]
                val path = positional.getOrNull(1)
                Parsed(StepKind.Search, "搜索", clip(if (path != null) "$query · $path" else query))
            }
            else -> run
        }
    }

    private fun stripShellWrapper(s: String): String {
        val m = Regex("^(?:/\\S*/)?(?:bash|sh|zsh)\\s+-l?c\\s+(['\"])(.*)\\1$").find(s)
        return m?.groupValues?.get(2)?.trim() ?: s
    }

    private fun tokenize(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (ch in s) {
            when {
                quote != null -> if (ch == quote) quote = null else cur.append(ch)
                ch == '\'' || ch == '"' -> quote = ch
                ch.isWhitespace() -> if (cur.isNotEmpty()) { out.add(cur.toString()); cur.clear() }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    // ------------------------------------------------------------ 工具（内置 + 插件）

    private val EDIT_TOOLS = setOf("write", "edit", "multi_edit", "multiedit", "str_replace_editor", "str_replace", "apply_patch", "create_file", "write_file", "edit_file", "self_write")
    fun isEditTool(name: String) = name.lowercase(Locale.ROOT) in EDIT_TOOLS

    fun tool(item: ChatItem.Tool, diff: ChatItem.Diff?): Step {
        val name = item.name.lowercase(Locale.ROOT)
        val input = item.input
        val state = when (item.status) {
            ToolStatus.Running -> StepState.Running
            ToolStatus.Success -> StepState.Done
            ToolStatus.Denied -> StepState.Denied
            ToolStatus.Failed -> StepState.Failed
        }
        fun step(kind: StepKind, verb: String, target: String?, meta: String = "", bad: Boolean = false) =
            Step(item.id, kind, verb, middleEllipsis(summarizeLinks(target.orEmpty()), TARGET_MAX), state, item.startedAt, item.durationMs, meta, bad, item, diff)
        val path = arg(input, "path", "file_path", "file", "filename", "target_file")
        val denied = if (item.status == ToolStatus.Denied) "已拒绝" else ""
        return when {
            name in EDIT_TOOLS -> {
                val verb = if (name == "write" || name == "create_file" || name == "write_file") "写入" else "编辑"
                step(StepKind.Edit, verb, path?.let(::basename) ?: diff?.path?.let(::basename), diff?.let(::diffMeta) ?: denied)
            }
            name in setOf("read", "read_file", "view", "self_read", "cat", "open_file") -> step(StepKind.Read, "读取", path?.let(::basename) ?: ToolLabel.fromArgs(input))
            name in setOf("ls", "list", "list_dir", "list_files", "glob") -> step(StepKind.List, "列出", arg(input, "pattern", "path", "dir", "directory") ?: ".")
            name in setOf("grep", "search", "rg", "codebase_search", "file_search") -> {
                val q = arg(input, "pattern", "query", "q", "regex")
                step(StepKind.Search, "搜索", listOfNotNull(q, arg(input, "path", "dir")).joinToString(" · "))
            }
            name.startsWith("web_search") || name == "hosted_search" -> step(StepKind.Search, "搜索网页", arg(input, "query", "q", "step") ?: ToolLabel.fromArgs(input))
            name == "web_fetch" || name == "web_render" -> step(StepKind.Web, "打开", arg(input, "url")?.let(::shortUrl) ?: ToolLabel.fromArgs(input))
            name == "phone_screenshot" || name == "app_screenshot" -> step(StepKind.Screen, "截图", arg(input, "app", "package", "reason"))
            name in setOf("phone_observe", "phone_query", "phone_status", "phone_device_status") -> step(StepKind.Screen, "读屏", arg(input, "query", "question", "app"))
            name in setOf("phone_extract", "phone_collect") -> step(StepKind.Screen, "读取屏幕内容", arg(input, "query", "what", "goal", "fields"))
            name == "phone_find" -> step(StepKind.Screen, "查找", arg(input, "text", "query", "target"))
            name == "phone_tap" -> step(StepKind.Tap, "点击", tapTarget(input))
            name == "phone_long_press" -> step(StepKind.Tap, "长按", tapTarget(input))
            name == "phone_type_text" -> step(StepKind.Type, "输入", arg(input, "text")?.let { "「" + clip(it, 32) + "」" })
            name == "phone_clear_text" -> step(StepKind.Type, "清空输入框", null)
            name == "phone_swipe" || name == "phone_scroll" -> step(StepKind.Tap, if (name == "phone_scroll") "滚动" else "滑动", directionLabel(arg(input, "direction", "dir")))
            name == "phone_back" -> step(StepKind.Tap, "返回", null)
            name == "phone_press_key" -> step(StepKind.Tap, "按键", arg(input, "key", "keycode"))
            name == "phone_launch_app" -> step(StepKind.Tap, "打开", arg(input, "app", "name", "label", "package", "packageName"))
            name == "phone_wait" -> step(StepKind.Tap, "等待", arg(input, "for", "until", "text", "ms")?.let { if (it.all(Char::isDigit)) "${it}ms" else it })
            name == "phone_do_steps" -> step(StepKind.Tap, "执行", ToolLabel.fromArgs(input))
            name == "phone_intent" -> step(StepKind.Tool, "系统动作", listOfNotNull(arg(input, "op"), arg(input, "url", "page", "query", "text", "title")).joinToString(" "))
            name == "phone_notifications" -> step(StepKind.Screen, "读取通知", arg(input, "app", "filter", "query"))
            name == "phone_notification_act" -> step(StepKind.Tap, "处理通知", arg(input, "action", "op"))
            name == "phone_handoff" -> step(StepKind.Tap, "交给你操作", arg(input, "reason", "message"))
            name == "phone_finish" -> step(StepKind.Tap, "结束手机操作", null)
            // m2.31：MCP 服务器工具 mcp__<server>__<tool> 显示「调用 <server> · <tool>」，附注带参数摘要。
            name.startsWith("mcp__") -> {
                val (server, tool) = mcpParts(item.name)
                step(StepKind.Tool, "调用", "$server · $tool", ToolLabel.fromArgs(input)?.let { clip(it, 40) } ?: denied)
            }
            name == "mcp_servers" -> step(StepKind.Tool, "查看 MCP 服务器", arg(input, "name"))
            name == "mcp_add" -> step(StepKind.Tool, "添加 MCP 服务器", arg(input, "name", "url", "command") ?: "导入配置")
            name == "mcp_remove" -> step(StepKind.Tool, "移除 MCP 服务器", arg(input, "name"))
            name == "mcp_restart" -> step(StepKind.Tool, if (runCatching { JSONObject(input).optBoolean("authorize") }.getOrDefault(false)) "授权 MCP 服务器" else "重连 MCP 服务器", arg(input, "name"))
            name == "mcp_resources" -> step(StepKind.Read, if (arg(input, "uri") != null) "读取 MCP 资源" else "列出 MCP 资源", arg(input, "uri", "server"))
            name == "mcp_prompts" -> step(StepKind.Read, if (arg(input, "name") != null) "获取 MCP 提示词" else "列出 MCP 提示词", arg(input, "name", "server"))
            name == "deliver_file" -> step(StepKind.Tool, "交付文件", path?.let(::basename) ?: arg(input, "name"))
            name in setOf("todo", "todowrite", "todo_write", "update_plan", "plan") -> step(StepKind.Plan, "更新计划", null)
            name in setOf("task", "agent", "subagent", "spawn_agent") -> step(StepKind.Agents, "子代理", arg(input, "description", "prompt", "title"))
            // m2.32 Ultra：派出子代理（进度到了以后这一步换成子代理组）；AI 查询 / 设置推理等级。
            name == "subagent_batch" -> step(StepKind.Agents, "派出子代理", runCatching { "${JSONObject(input).optJSONArray("tasks")?.length() ?: 0} 个并行" }.getOrNull())
            name == "reasoning_level" -> {
                val o = runCatching { JSONObject(input) }.getOrNull()
                if (o?.optString("action") == "set") step(StepKind.Tool, "设置推理等级", app.hoshino.harness.core.ReasoningEffort.parse(o.optString("level"))?.label ?: o.optString("level"))
                else step(StepKind.Tool, "查看推理等级", null)
            }
            name == "bash" || name == "terminal" || name == "system_shell" -> {
                val p = parseCommand(arg(input, "command", "cmd") ?: item.summary)
                Step(item.id, p.kind, p.verb, p.target, state, item.startedAt, item.durationMs, denied, false, item)
            }
            else -> {
                // 插件工具：Codex「Called 工具名」+ 我们从参数里挑一个最能说明意图的字段。
                val brief = item.summary.trim().takeIf { it.isNotEmpty() && it != item.name } ?: ToolLabel.fromArgs(input)
                Step(item.id, StepKind.Tool, "调用", if (brief.isNullOrBlank()) item.name else item.name + " · " + middleEllipsis(summarizeLinks(brief), 40), state, item.startedAt, item.durationMs, denied, false, item, diff)
            }
        }
    }

    // ------------------------------------------------------------ 小工具

    /** mcp__<server>__<tool> → (server, tool)；服务器名里没有双下划线（内核 serverName 只留字母数字 _ -，连续下划线照样可能），按第一个 __ 切。 */
    fun mcpParts(name: String): Pair<String, String> {
        val rest = name.removePrefix("mcp__")
        val i = rest.indexOf("__")
        return if (i <= 0) rest to "" else rest.substring(0, i) to rest.substring(i + 2)
    }

    fun diffMeta(d: ChatItem.Diff): String = "+${d.added} −${d.removed}"

    fun approvalTarget(item: ChatItem.Approval): String {
        val cmd = item.command.lineSequence().firstOrNull()?.trim().orEmpty()
        return clip(cmd.ifEmpty { item.title })
    }

    /** 推理摘要的标题：Codex 取推理里的第一个 **粗体**；没有就取第一行。 */
    fun reasoningHeadline(text: String): String {
        Regex("\\*\\*(.{1,80}?)\\*\\*").find(text)?.let { return clip(it.groupValues[1].trim(), 40) }
        val first = text.lineSequence().map { it.trim().trimStart('#', '-', '*', ' ') }.firstOrNull { it.isNotEmpty() } ?: return ""
        return clip(first, 40)
    }

    private fun tapTarget(input: String): String? {
        arg(input, "text", "label", "target", "desc", "description", "content_desc", "name", "id", "resource_id")?.let { return it }
        val o = runCatching { JSONObject(input) }.getOrNull() ?: return null
        if (o.has("x") && o.has("y")) return "(${o.opt("x")}, ${o.opt("y")})"
        return null
    }

    private fun directionLabel(d: String?): String? = when (d?.lowercase(Locale.ROOT)) {
        null -> null
        "up" -> "向上"; "down" -> "向下"; "left" -> "向左"; "right" -> "向右"
        else -> d
    }

    private fun shortUrl(url: String): String =
        conversationLink(url)?.summary?.let { middleEllipsis(it, TARGET_MAX) } ?: clip(url)

    private fun summarizeLinks(text: String): String {
        val links = conversationLinks(text)
        if (links.isEmpty()) return text
        return StringBuilder(text).apply {
            for (range in links.asReversed()) replace(range.start, range.end, range.link.summary)
        }.toString()
    }

    fun arg(input: String, vararg keys: String): String? {
        val o = runCatching { JSONObject(input) }.getOrNull()
        if (o != null) {
            for (k in keys) {
                val v = o.opt(k)
                if (v is String && v.isNotBlank()) return v.trim()
                if (v is Number) return v.toString()
            }
            return null
        }
        // 参数被截断（只留开头）时按键名在原文里找。
        for (k in keys) Regex("\"$k\"\\s*:\\s*\"([^\"]{1,300})").find(input)?.let { return it.groupValues[1] }
        return null
    }

    fun basename(path: String): String = path.trim().trimEnd('/').substringAfterLast('/').ifEmpty { path }

    fun clip(s: String, max: Int = TARGET_MAX): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= max) one else one.take(max - 1) + "…"
    }
}

/** 输出预览（Codex output_lines）：只看尾部 [keep] 行，前面省略的报「… 前 N 行」。 */
@Immutable
data class OutputPreview(val lines: List<String>, val omitted: Int) {
    companion object {
        fun tail(output: String, keep: Int): OutputPreview {
            val trimmed = output.trimEnd('\n', '\r', ' ')
            if (trimmed.isEmpty()) return OutputPreview(emptyList(), 0)
            val all = trimmed.split('\n')
            return if (all.size <= keep) OutputPreview(all, 0) else OutputPreview(all.takeLast(keep), all.size - keep)
        }
    }
}

/** 步骤耗时：<0.1s 不显示，<10s 带一位小数（0.4s、3.2s），再长按 1m 23s。 */
fun formatStepDuration(ms: Long): String = when {
    ms < 100L -> ""
    ms < 60_000L -> formatLiveElapsed(ms)
    else -> formatElapsed(ms)
}

/** 整轮用时：12s、1m 23s、1h 02m。 */
fun formatElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${(s % 60).toString().padStart(2, '0')}s"
        else -> String.format(Locale.US, "%dh %02dm", s / 3600, (s % 3600) / 60)
    }
}
