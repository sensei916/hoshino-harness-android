package app.hoshino.harness.core

import androidx.compose.runtime.Immutable

/** 消息流中的一条可渲染项。由 [SessionStore] 从 [HarnessEvent] 归约得到。所有字段不可变，Compose 可据此跳过重组。 */
@Immutable
sealed interface ChatItem {
    val id: String

    @Immutable
    data class User(override val id: String, val text: String, val attachments: List<Attachment>, val steer: Boolean) : ChatItem

    /** 思考文本是追加式 [StreamText]：每个 delta O(delta)，相等判断 O(1)。 */
    @Immutable
    data class Thinking(override val id: String, val content: StreamText, val running: Boolean, val startedAt: Long, val durationMs: Long, val lastProgressAt: Long = startedAt) : ChatItem {
        constructor(id: String, text: String, running: Boolean, startedAt: Long, durationMs: Long) : this(id, StreamText.of(text), running, startedAt, durationMs)
        val text: String get() = content.toString()
    }

    /** 回答文本是追加式 [StreamText]；界面用增量 Markdown 解析直接读 [content]，[markdown] 只在复制/导出时物化。 */
    @Immutable
    data class Assistant(override val id: String, val content: StreamText, val streaming: Boolean) : ChatItem {
        constructor(id: String, markdown: String, streaming: Boolean) : this(id, StreamText.of(markdown), streaming)
        val markdown: String get() = content.toString()
    }

    /**
     * [input] 只保留开头、[output] 只保留尾部（各约 64 KiB，见 [OutputTail]）；[inputLength]/[outputLength] 是真实总长度。
     * 完整内容在 dsh 会话日志里，[callId] 不为空时可经 [HarnessClient.fullToolOutput] 按需读取。
     */
    @Immutable
    data class Tool(
        override val id: String,
        val name: String,
        val summary: String,
        val input: String,
        val output: String,
        val status: ToolStatus,
        val inputLength: Long = input.length.toLong(),
        val outputLength: Long = output.length.toLong(),
        val callId: String? = null,
        /** 无审批模式下自动放行（M2.7）：过程组里显示一行审计。 */
        val autoApproved: Boolean = false,
        /** m2.29：开始时刻（归约时打点，0 = 未知）与耗时（结束时写入）。步骤流显示「进行中 3s / 完成 1.2s」。 */
        val startedAt: Long = 0L,
        val durationMs: Long = 0L,
        val recordedAt: Long? = null,
        val lastProgressAt: Long = startedAt,
    ) : ChatItem {
        val outputTruncated: Boolean get() = outputLength > output.length
    }

    @Immutable
    data class Terminal(
        override val id: String,
        val command: String,
        val output: String,
        val status: ToolStatus,
        val exitCode: Int?,
        val autoApproved: Boolean,
        val outputLength: Long = output.length.toLong(),
        val callId: String? = null,
        /** m2.29：同 [Tool.startedAt] / [Tool.durationMs]。 */
        val startedAt: Long = 0L,
        val durationMs: Long = 0L,
        val recordedAt: Long? = null,
        val lastProgressAt: Long = startedAt,
    ) : ChatItem {
        val outputTruncated: Boolean get() = outputLength > output.length
    }

    @Immutable
    data class Diff(override val id: String, val path: String, val lines: List<DiffLine>, val state: DiffState) : ChatItem {
        val added: Int get() = lines.count { it.type == DiffLineType.Add }
        val removed: Int get() = lines.count { it.type == DiffLineType.Remove }
    }
    @Immutable
    data class Subagents(override val id: String, val title: String, val workflow: Boolean, val tasks: List<SubTask>) : ChatItem
    @Immutable
    data class Approval(
        override val id: String,
        val title: String,
        val detail: String,
        val command: String,
        val decision: ApprovalDecision?,
        val oneShot: Boolean = false,
    ) : ChatItem
    @Immutable
    data class Question(
        override val id: String,
        val header: String,
        val question: String,
        val options: List<QuestionOption>,
        val allowFreeText: Boolean,
        val answer: String?,
    ) : ChatItem
    @Immutable
    data class Todos(override val id: String, val title: String, val items: List<TodoItem>) : ChatItem
    @Immutable
    data class GoalCard(override val id: String, val goal: Goal) : ChatItem
    @Immutable
    data class ScheduleCard(override val id: String, val schedule: Schedule) : ChatItem
    @Immutable
    data class Notice(override val id: String, val text: String) : ChatItem
    @Immutable
    data class UsageFooter(override val id: String, val usage: Usage) : ChatItem
}

@Immutable
data class QueuedMessage(val id: String, val text: String, val attachments: List<Attachment>,
    /** Only user-submitted local followups carry routing. The kernel outbox owns waiting: entries. */
    val turnOptions: TurnOptions? = null)

/**
 * 一个展示分组（一轮）：从一条用户消息开始到下一条用户消息之前（与原 presentTurns 的分组规则一致）。
 *
 * 用身份相等：已完成的轮次在后续更新里始终是同一个实例，UI 可以按引用缓存它的展示结果，流式更新只替换最后一组。
 */
@Immutable
class TurnItems(val key: String, val items: List<ChatItem>) {
    override fun toString() = "TurnItems($key, ${items.size} items)"
}

/** 一次 dsh 轮次（turn/start）落在哪个展示分组上，以及它的开始时间。 */
@Immutable
data class TurnMark(
    val turnId: String,
    val groupKey: String,
    val startedAt: Long,
    val finishedAt: Long = 0L,
    val elapsedStart: Long? = null,
    val elapsedMs: Long? = null,
    val replayed: Boolean = false,
)

@Immutable
data class SessionState(
    val turns: List<TurnItems> = emptyList(),
    val trajectory: List<TrajectoryEntry> = emptyList(),
    val running: Boolean = false,
    val currentTurnId: String? = null,
    val contextUsage: ContextUsage = ContextUsage(0, 128_000, emptyList()),
    val stats: SessionStats = SessionStats(0, 0, 0, 0, 0, 0L, 0),
    val queued: List<QueuedMessage> = emptyList(),
    /** 本会话交付的文件（按交付顺序）。归属轮次由 UI 按 [turnMarks] 计算。 */
    val deliveries: List<DeliveredFile> = emptyList(),
    /** 按开始顺序排列的轮次标记。 */
    val turnMarks: List<TurnMark> = emptyList(),
    internal val pendingTurn: TurnMark? = null,
    internal val trajectorySeq: Int = 0,
) {
    /** 扁平条目列表（兼容旧调用方：复制会话、长截图、轨迹页）。按需计算并缓存在这个快照上。 */
    val items: List<ChatItem> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (turns.size == 1) turns[0].items else turns.flatMap { it.items }
    }

    companion object {
        /** 把一份扁平条目列表按用户消息分组（测试与只读视图使用）。 */
        fun of(items: List<ChatItem>): SessionState {
            val groups = mutableListOf<MutableList<ChatItem>>()
            for (item in items) { if (item is ChatItem.User || groups.isEmpty()) groups.add(mutableListOf()); groups.last().add(item) }
            return SessionState(turns = groups.map { TurnItems(it.first().id, it.toList()) })
        }
    }
}
