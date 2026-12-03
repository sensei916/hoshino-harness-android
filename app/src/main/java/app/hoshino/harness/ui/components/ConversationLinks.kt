package app.hoshino.harness.ui.components

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal enum class LinkKind(val mark: String) {
    Web("●"), Repository("⌘"), Document("▤"), Video("▶"), Download("↓"),
}

internal data class ConversationLink(
    val url: String,
    val host: String,
    val path: String,
    val label: String,
    val kind: LinkKind,
) {
    val summary: String get() = if (path.isBlank()) host else "$host · ${middleEllipsis(path, 25)}"
}

internal data class LinkRange(val start: Int, val end: Int, val link: ConversationLink)

private val http = Regex("https?://", RegexOption.IGNORE_CASE)
private val tracking = setOf("fbclid", "gclid", "dclid", "msclkid", "igshid", "mc_cid", "mc_eid")
private val cjkPunctuation = "，。！？；、：）】》」』〈《（【「『"
private const val MAX_LINK = 8192

internal fun conversationLink(url: String, anchor: String = ""): ConversationLink? {
    if (url.length > MAX_LINK || !http.containsMatchIn(url.take(8))) return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "https" && scheme != "http" || uri.host == null || uri.userInfo != null) return null
    val hostname = uri.host.lowercase(Locale.ROOT)
    val host = hostname.removePrefix("www.") + (if (uri.port >= 0) ":${uri.port}" else "")
    val segments = uri.rawPath.orEmpty().split('/').filter(String::isNotBlank).map(::decodeForDisplay)
    val leaf = segments.lastOrNull().orEmpty()
    val path = when {
        segments.size > 2 -> "…/$leaf"
        else -> segments.joinToString("/")
    }
    val keys = uri.rawQuery.orEmpty().split('&').map { decodeForDisplay(it.substringBefore('=')) }
        .filter { it.isNotBlank() && !it.startsWith("utm_", ignoreCase = true) && it.lowercase(Locale.ROOT) !in tracking }
    val defaultLabel = if (path.isEmpty()) host else "$host/$path"
    // Only a known semantic query value can become a label. Other query values may contain credentials.
    val queryLabel = if (hostname in setOf("youtube.com", "www.youtube.com") && "v" in keys) "YouTube 视频" else ""
    val label = anchor.trim().takeUnless { it.isBlank() || http.containsMatchIn(it) } ?: queryLabel.ifBlank {
        if (defaultLabel.length > 36 && leaf.isNotBlank()) "$host/…/${middleEllipsis(leaf, 17)}" else defaultLabel
    }
    val kind = when {
        leaf.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("zip", "gz", "xz", "apk", "dmg", "exe", "7z", "rar") -> LinkKind.Download
        hostname in setOf("github.com", "www.github.com", "gitlab.com", "www.gitlab.com", "codeberg.org") -> LinkKind.Repository
        hostname in setOf("youtube.com", "www.youtube.com", "youtu.be", "www.bilibili.com", "bilibili.com", "b23.tv", "vimeo.com") -> LinkKind.Video
        hostname.startsWith("docs.") || leaf.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("md", "pdf", "docx", "xlsx", "txt", "pptx") -> LinkKind.Document
        else -> LinkKind.Web
    }
    return ConversationLink(url, host, path, middleEllipsis(label, 36), kind)
}

private fun decodeForDisplay(encoded: String): String =
    runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), Charsets.UTF_8.name()) }.getOrDefault(encoded)
        .filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

internal fun middleEllipsis(text: String, limit: Int): String {
    val count = text.codePointCount(0, text.length)
    if (count <= limit) return text
    val tail = (limit - 1) / 2
    return text.substring(0, text.offsetByCodePoints(0, limit - 1 - tail)) + "…" +
        text.substring(text.offsetByCodePoints(text.length, -tail))
}

internal fun conversationLinks(text: String): List<LinkRange> = buildList {
    var i = 0
    while (i < text.length) {
        if (text[i] == '\\') {
            i += 2
            continue
        }
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end != -1) {
                i = end + 1
                continue
            }
        }
        val markdown = if (text[i] == '[') markdownLink(text, i) else null
        if (markdown != null) {
            add(markdown)
            i = markdown.end
            continue
        }
        val angle = text[i] == '<'
        val start = if (angle) i + 1 else i
        if (http.matchesAt(text, start)) {
            val end = if (angle) text.indexOf('>', start + 1).takeIf { it - start in 1..MAX_LINK }
                else bareLinkEnd(text, start)
            if (end != null) {
                val link = conversationLink(text.substring(start, end))
                if (link != null) add(LinkRange(i, if (angle) end + 1 else end, link))
                i = if (angle) end + 1 else end
                continue
            }
        }
        i++
    }
}

private fun markdownLink(text: String, start: Int): LinkRange? {
    val labelEnd = balancedEnd(text, start, '[', ']', 1024) ?: return null
    val open = labelEnd + 1
    if (text.getOrNull(open) != '(') return null
    val close = balancedEnd(text, open, '(', ')', MAX_LINK) ?: return null
    val body = text.substring(open + 1, close).trim()
    val destination = if (body.startsWith('<')) {
        val end = body.indexOf('>')
        if (end < 0) return null
        body.substring(1, end)
    } else body.takeWhile { !it.isWhitespace() }
    val name = text.substring(start + 1, labelEnd).replace("**", "").replace("`", "")
    val link = conversationLink(destination.replace("\\(", "(").replace("\\)", ")"), name) ?: return null
    return LinkRange(start, close + 1, link)
}

private fun balancedEnd(text: String, start: Int, open: Char, close: Char, limit: Int): Int? {
    var depth = 0
    var escaped = false
    for (index in start until minOf(text.length, start + limit)) {
        val ch = text[index]
        if (!escaped) {
            if (ch == open) depth++
            if (ch == close && --depth == 0) return index
        }
        escaped = ch == '\\' && !escaped
    }
    return null
}

private fun bareLinkEnd(text: String, start: Int): Int {
    var depth = 0
    var end = start + if (text.regionMatches(start, "https://", 0, 8, ignoreCase = true)) 8 else 7
    val limit = minOf(text.length, start + MAX_LINK)
    while (end < limit) {
        val ch = text[end]
        if (ch.isWhitespace() || ch in "<>\"'`{}$cjkPunctuation") break
        if (ch == '(') depth++
        if (ch == ')' && depth-- == 0) break
        // In Chinese prose an unbracketed URL can be followed immediately by ordinary Han text.
        if (Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN) break
        end++
    }
    while (end > start + 8 && text[end - 1] in ".,;:!?*") end--
    return end
}
