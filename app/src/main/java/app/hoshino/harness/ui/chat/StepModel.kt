package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.formatElapsed
import app.hoshino.harness.core.formatLiveElapsed
import androidx.compose.runtime.Immutable
import app.hoshino.harness.core.ChatItem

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
