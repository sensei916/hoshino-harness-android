package app.hoshino.harness.core

/**
 * m3.4 对话消息操作（删除 / 撤回 / 编辑 / 重试）的纯规则。
 * 一律落成「把一段 seq 从模型上下文与界面里去掉」：内核插件 hoshino-stability 按消息 id 排除，
 * 会话完整性守卫再把截断处补齐（不留孤儿 tool_call）；界面按 [HiddenRanges] 在重放时跳过这些事件。
 */
object MessageOps {
    /** durable 事件条目 id 是 `e:<seq>`。 */
    fun seqOf(id: String): Int? = if (id.startsWith("e:")) id.substring(2).toIntOrNull() else null

    /** [fromIndex, toIndex) 是界面条目区间；[user] 是这一段开头的那条用户消息。 */
    data class Span(val fromIndex: Int, val toIndex: Int, val user: ChatItem.User) {
        fun ids(items: List<ChatItem>): List<String> = items.subList(fromIndex, toIndex).map { it.id }
    }

    private fun isTurnStart(item: ChatItem) = item is ChatItem.User && !item.steer && seqOf(item.id) != null

    /** 条目所在的一轮：从它（或它之前最近的）用户消息到下一条用户消息之前。 */
    fun roundOf(items: List<ChatItem>, itemId: String): Span? {
        val i = items.indexOfFirst { it.id == itemId }.takeIf { it >= 0 } ?: return null
        val start = (i downTo 0).firstOrNull { isTurnStart(items[it]) } ?: return null
        val end = (start + 1 until items.size).firstOrNull { isTurnStart(items[it]) } ?: items.size
        return Span(start, end, items[start] as ChatItem.User)
    }

    /** 从这一轮的用户消息一直到会话末尾（编辑 / 重试 / 撤回丢弃其后全部内容）。 */
    fun tailFrom(items: List<ChatItem>, itemId: String): Span? = roundOf(items, itemId)?.copy(toIndex = items.size)

    fun isLastRound(items: List<ChatItem>, itemId: String): Boolean = roundOf(items, itemId)?.toIndex == items.size

    /** 交给内核的 seq 区间：起点是用户消息的 seq，终点是区间之后第一条带 seq 的条目（null = 到末尾）。 */
    fun seqRange(items: List<ChatItem>, span: Span): Pair<Int, Int?>? {
        val from = seqOf(span.user.id) ?: return null
        val to = if (span.toIndex >= items.size) null else items.subList(span.toIndex, items.size).firstNotNullOfOrNull { seqOf(it.id) }
        return from to to
    }

    /** 重试 / 编辑要求原消息可以原样再发（附件只在仍是本机文件时可用；文本必须非空或有附件）。 */
    fun canResend(user: ChatItem.User): Boolean = user.text.isNotBlank() || user.attachments.isNotEmpty()
}

/** 被删掉的 seq 区间集合，序列化成 `a-b,c-d`（b 为开区间上界）。 */
data class HiddenRanges(val ranges: List<IntRange> = emptyList()) {
    operator fun contains(seq: Int): Boolean = ranges.any { seq in it }
    fun plus(from: Int, toExclusive: Int): HiddenRanges =
        if (toExclusive <= from) this else HiddenRanges(merge(ranges + listOf(from until toExclusive)))
    fun serialize(): String = ranges.joinToString(",") { "${it.first}-${it.last + 1}" }
    val isEmpty: Boolean get() = ranges.isEmpty()

    companion object {
        fun parse(raw: String?): HiddenRanges = HiddenRanges(merge(raw.orEmpty().split(',').mapNotNull { part ->
            val (a, b) = part.split('-').takeIf { it.size == 2 } ?: return@mapNotNull null
            val from = a.trim().toIntOrNull() ?: return@mapNotNull null
            val to = b.trim().toIntOrNull() ?: return@mapNotNull null
            if (to > from) from until to else null
        }))
        private fun merge(list: List<IntRange>): List<IntRange> {
            val sorted = list.sortedBy { it.first }
            val out = mutableListOf<IntRange>()
            for (r in sorted) {
                val last = out.lastOrNull()
                if (last != null && r.first <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, r.last) else out += r
            }
            return out
        }
    }
}

/** 人话错误诊断卡：一句原因 + 一个最直接的自愈动作 + 折叠的技术详情。 */
object StabilityErrors {
    enum class Action(val label: String) {
        Retry("重试"), Compact("压缩上下文并继续"), DropImages("去掉图片继续"), Settings("去检查模型设置"), Edit("修改后重发"), ExplainReceipt("让 AI 补充说明"), None("")
    }
    data class Info(val reason: String, val action: Action, val technical: String)

    /** 卡片的 Notice 文本格式：第一行人话原因，`\u2063` 后面是技术详情。 */
    const val SEP = "\u2063"
    const val ACTION_TAG = "\u2062"

    fun describe(code: String?, status: Int?, message: String?): Pair<String, Action> {
        val m = message.orEmpty().lowercase()
        val c = code.orEmpty().uppercase()
        val s = status ?: Regex("""^\s*([1-5]\d\d)\b""").find(message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        fun has(vararg words: String) = words.any { m.contains(it) }
        return when {
            c == "CONTEXT_WINDOW_EXCEEDED" || s == 413 || has("context length", "context_length", "context window", "too many tokens", "prompt is too long", "payload too large", "上下文") ->
                "当前对话太长，超过了模型一次能读的字数" to Action.Compact
            has("image", "vision", "image_url") && has("not support", "unsupported", "invalid", "不支持") -> "这个模型不支持直接看图" to Action.DropImages
            s == 401 || c == "AUTH" || c == "INVALID_CREDENTIAL" -> "API Key 无效或没有权限" to Action.Settings
            s == 402 || c == "QUOTA" || has("insufficient_quota", "余额", "balance") -> "模型账户余额或额度用完了" to Action.Settings
            s == 403 -> "服务商拒绝访问（权限不足）" to Action.Settings
            s == 404 || has("model not found", "model_not_found", "does not exist") -> "模型名填错了，服务商那里没有这个模型" to Action.Settings
            s == 429 || c == "RATE_LIMIT" -> "服务商现在访问太挤，触发了限流（已自动重试过）" to Action.Retry
            s == 408 || c == "TIMEOUT" -> "模型服务响应超时（已自动重试过）" to Action.Retry
            (s != null && s >= 500) || c == "SERVER" -> "模型服务暂时出错（已自动重试过）" to Action.Retry
            c == "EMPTY_RESPONSE" -> "模型返回了空回复" to Action.Retry
            c == "TRANSPORT" || has("fetch failed", "econnreset", "socket", "terminated", "network", "etimedout", "enotfound", "tls") -> "网络连接中断了（已自动重试过）" to Action.Retry
            has("content_filter", "safety", "敏感", "违规") -> "模型拒绝处理这段内容" to Action.Edit
            else -> "请求没有完成" to Action.Retry
        }
    }

    fun noticeText(reason: String, action: Action, technical: String): String = "$reason$ACTION_TAG${action.name}$SEP$technical"

    fun parse(text: String): Info? {
        if (!text.contains(SEP)) return null
        val head = text.substringBefore(SEP)
        val technical = text.substringAfter(SEP)
        val reason = head.substringBefore(ACTION_TAG)
        val action = head.substringAfter(ACTION_TAG, "Retry").let { name -> Action.entries.firstOrNull { it.name == name } ?: Action.Retry }
        return Info(reason, action, technical)
    }
}
