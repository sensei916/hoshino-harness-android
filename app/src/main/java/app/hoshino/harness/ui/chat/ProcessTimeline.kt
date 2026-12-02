package app.hoshino.harness.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme

/** 过程组里每个条目展示用的原始文本（不走 Markdown 解析，长输出只读内存里的尾部）。 */
internal fun ChatItem.processText(): String = when (this) {
    is ChatItem.Thinking -> text
    is ChatItem.Tool -> "参数\n$input\n\n结果\n$output"
    is ChatItem.Terminal -> "$ $command\n$output"
    else -> plainText()
}

/**
 * m2.25：「过程」里工具这一行写什么。内核的 tool/call 事件不带摘要（summary 与 name 相同），m2.23 之前只显示裸工具名
 * （「phone_do_steps」「read」），看不出在做什么。现在：有独立摘要用摘要；否则从参数 JSON 里取最能说明意图的一个字段
 * （命令、路径、网址、搜索词、App、文字…），截到 48 字，拼成「工具名 · 摘要」。纯函数，单测见 ToolLabelTest。
 */
object ToolLabel {
    private val KEYS = listOf("summary", "description", "goal", "command", "cmd", "path", "file_path", "file", "url", "query", "q", "pattern", "app", "package", "packageName", "text", "title", "name", "message", "prompt", "id")
    const val MAX = 48

    fun of(name: String, summary: String, input: String): String {
        val own = summary.trim().takeIf { it.isNotEmpty() && it != name }
        val brief = own ?: fromArgs(input)
        return if (brief.isNullOrBlank()) name else "$name · ${clip(brief)}"
    }

    fun fromArgs(input: String): String? {
        val json = runCatching { org.json.JSONObject(input) }.getOrNull()
            // 参数很长时这里只留了开头（JSON 不完整）：按键名直接在原文里找。
            ?: return Regex("\"(" + KEYS.joinToString("|") + ")\"\\s*:\\s*\"([^\"]{1,200})").find(input)?.groupValues?.get(2)
        for (k in KEYS) {
            val v = json.opt(k)
            if (v is String && v.isNotBlank()) return v
            if (v is Number || v is Boolean) return "$k=$v"
        }
        // 批量步骤（phone_do_steps 等）：说几步、第一步做什么。
        json.optJSONArray("steps")?.let { arr ->
            val first = arr.optJSONObject(0)?.let { o -> listOf("action", "op", "type", "kind").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() } } }
            return "${arr.length()} 步" + (first?.let { "：$it…" } ?: "")
        }
        // 兜底：第一个短字符串字段。
        val it = json.keys()
        while (it.hasNext()) { val k = it.next(); val v = json.opt(k); if (v is String && v.isNotBlank() && v.length <= 200) return v }
        return null
    }

    private fun clip(s: String): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= MAX) one else one.take(MAX - 1) + "…"
    }
}
