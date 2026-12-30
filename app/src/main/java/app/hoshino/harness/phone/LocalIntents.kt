package app.hoshino.harness.phone

import org.json.JSONArray
import org.json.JSONObject

internal object LocalIntents {
    private val link = Regex("""https?://[^\s<>()，。；]+""")
    private val tracking = Regex("""(?i)^(utm_[^=]+|fbclid|gclid|spm)=""")
    fun choices(value: String): List<Pair<String, String>> {
        val text = value.take(32000)
        if (text.isBlank()) return emptyList()
        val variants = linkedMapOf<String,String>()
        val trim = text.trim()
        val clean = trim.lines().map { it.trim().replace(Regex("[ \\t]+")," ") }.filter(String::isNotBlank)
        variants["清理空白"] = clean.joinToString("\n")
        if (clean.distinct().size != clean.size) variants["合并重复行"] = clean.distinct().joinToString("\n")
        val urls = link.findAll(text).map { it.value }.distinct().take(50).toList()
        if (urls.isNotEmpty()) {
            variants["提取链接"] = urls.joinToString("\n")
            variants["移除追踪参数"] = link.replace(text) { match ->
                val url = match.value
                val prefix = url.substringBefore('#')
                if ('?' !in prefix) url else {
                    val params = prefix.substringAfter('?').split('&').filterNot { tracking.containsMatchIn(it) }
                    prefix.substringBefore('?') + (if (params.isEmpty()) "" else "?" + params.joinToString("&")) + url.drop(prefix.length)
                }
            }
        }
        if (trim.length < 16000 && trim.count { it=='{' || it=='[' } < 80) runCatching {
            when (trim.first()) {
                '{' -> variants["排版 JSON"] = JSONObject(trim).toString(2)
                '[' -> variants["排版 JSON"] = JSONArray(trim).toString(2)
            }
        }
        return variants.entries.filter { it.value != text && it.value.isNotBlank() }.map { it.key to it.value.take(32000) }
    }
}
