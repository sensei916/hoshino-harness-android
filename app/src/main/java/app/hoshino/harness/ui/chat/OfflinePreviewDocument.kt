package app.hoshino.harness.ui.chat

import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale

/** An isolated viewer for a single, self-contained delivery. Never serves workspace paths. */
internal object OfflinePreviewDocument {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
        "img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none'; " +
        "frame-src 'none'; worker-src 'none'; object-src 'none'; form-action 'none'; base-uri 'none'"

    private fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    fun supports(name: String): Boolean = extension(name) in setOf("html", "htm", "svg")

    fun read(file: File): String {
        if (!supports(file.name)) throw IOException("仅支持独立的 HTML 或 SVG 文件")
        val bytes = file.inputStream().use { input ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            buffer.copyOf(size)
        }
        if (bytes.size > MAX_BYTES) throw IOException("文件超过 2 MiB，请用其他应用打开")
        if (bytes.isEmpty()) throw IOException("文件没有内容")
        return wrap(file.name, bytes)
    }

    internal fun wrap(name: String, bytes: ByteArray): String {
        require(supports(name))
        val header = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$CSP">"""
        val inner = if (extension(name) == "svg") {
            val encoded = Base64.getEncoder().encodeToString(bytes)
            header + """<meta name="viewport" content="width=device-width,initial-scale=1"><style>body{margin:0;min-height:100vh;display:grid;place-items:center}img{max-width:100%;max-height:100vh}</style><img alt="" src="data:image/svg+xml;base64,$encoded">"""
        } else {
            // The untrusted document is inserted only as text within this one attribute.
            header + bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
        val srcdoc = buildString {
            inner.forEach { c ->
                when (c) {
                    '&' -> append("&amp;")
                    '"' -> append("&quot;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    else -> append(c)
                }
            }
        }
        // No allow-same-origin, popups, forms, downloads, or top-level navigation.
        return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body,iframe{margin:0;width:100%;height:100%;border:0;display:block}html{overflow:hidden}</style></head><body><iframe title="离线预览" sandbox="allow-scripts" srcdoc="$srcdoc"></iframe></body></html>"""
    }
}
