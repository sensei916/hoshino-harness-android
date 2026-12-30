package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ContextLensSheet(id: String, lens: JSONObject, stats: JSONObject, refresh: () -> Unit) {
    val c = HoshinoTheme.colors
    val prefs = lens.child("preferences")
    val cache = stats.child("cache")
    val bytes = lens.child("bytes")
    val buckets = listOf("system" to "系统", "tools" to "工具定义", "user" to "用户", "assistant" to "回答",
        "tool" to "工具回执", "other" to "其他")
    val total = buckets.sumOf { bytes.optLong(it.first) }
    val scope = rememberCoroutineScope()
    var pin by remember(id, prefs.optString("pin")) { mutableStateOf(prefs.optString("pin")) }
    var trim by remember(id, prefs.optBoolean("trim")) { mutableStateOf(prefs.optBoolean("trim")) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(id) { mutableStateOf("") }
    fun perform(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { message = block(); refresh() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "操作未完成，请检查内核状态和输入内容。" }
            finally { busy = false }
        }
    }
    M4Card {
        M4Heading("上下文显微镜", HIcons.Layers, if (total > 0) countText(total)+" B" else "")
        if (total == 0L) M4Note("等待下一次模型请求。")
        else {
            for ((key, label) in buckets) {
                val n = bytes.optLong(key)
                if (n == 0L) continue
                val ratio = n.toFloat() / total
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    M4Note(label, Modifier.width(72.dp))
                    Box(Modifier.weight(1f).height(10.dp).background(c.fill, CircleShape)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceIn(.01f,1f)).background(
                            if (key in listOf("tools","tool")) M4Blue else M4Mint, CircleShape))
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("${(100*ratio).toInt()}%", style = HoshinoTheme.type.codeSmall, color = c.text)
                }
            }
            M4Note("按最近请求的字节数分布。服务商累计报告缓存读取 ${countText(cache.optLong("cachedTokens"))} Token。")
        }
        val diet = lens.child("terminal")
        if (diet.optInt("events") > 0) M4Note("工具输出  ${countText(diet.optLong("rawBytes"))} → ${countText(diet.optLong("briefBytes"))} B", tint = M4Mint)
        if (diet.optInt("memoHits") > 0) M4Note("已用短引用替代 " + diet.optInt("memoHits") + " 次重复读取。可在当前会话要求取回原文。")
        for (core in listOf("codex","dsh")) {
            val guard = lens.optJSONObject(core) ?: continue
            val reason = when (guard.optString("reason")) {
                "system" -> "系统指令已改变"; "tools" -> "工具定义已改变"; "model" -> "更换模型"
                "hit" -> "前缀一致"; else -> "首次请求"
            }
            M4Note("${core.uppercase()}  ·  ${reason}  ·  ${guard.optInt("breaks")} 次断点")
        }
    }
    M4Card {
        M4Heading("会话记忆", HIcons.Edit)
        OutlinedTextField(value = pin, onValueChange = { pin = it.take(2048) },
            modifier = Modifier.fillMaxWidth(), label = { Text("固定需求") }, minLines = 2, maxLines = 6)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("省略旧工具长回执", color = c.text, style = HoshinoTheme.type.bodyMedium)
                M4Note("从下次请求起生效，原始会话保留。")
            }
            Switch(trim, { trim = it })
        }
        if (prefs.optInt("omittedBytes") > 0) M4Note("最近请求减少 ${prefs.optInt("omittedBytes")} B")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            M4Action("保存", Modifier.weight(1f), active = true, enabled = !busy && id.isNotBlank()) {
                perform { controlM4(id, "preferences", JSONObject().put("pin",pin).put("trim",trim)); "本会话设置已保存" }
            }
            M4Action("压缩历史", Modifier.weight(1f), enabled = !busy && id.isNotBlank()) {
                perform { contextM4(id, "compact").optString("text","完成") }
            }
        }
        if (message.isNotEmpty()) M4Note(message.take(240))
    }
}
