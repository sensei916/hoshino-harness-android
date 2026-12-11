package app.hoshino.harness.core

import app.hoshino.harness.ui.squad.SquadDocumentText
import org.json.JSONArray
import org.json.JSONObject

internal const val DOCUMENT_REFERENCE_LIMIT = 9

internal class DocumentReferenceUnavailable(name: String) :
    IllegalStateException("「${LocalDocumentRefs.cleanLabel(name)}」暂时无法读取，请重新选择原文件后再发。")

internal fun LocalDocumentRef.toChatAttachment(): Attachment = Attachment(
    LocalDocumentRefs.PREFIX + id, LocalDocumentRefs.cleanLabel(name), AttachmentKind.File,
    referenceSizeLabel(bytes),
)

private fun referenceSizeLabel(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "原文件引用 · 大小未知"
    val (scale, unit) = when {
        bytes >= (1L shl 40) -> (1L shl 40) to "TB"
        bytes >= (1L shl 30) -> (1L shl 30) to "GB"
        bytes >= (1L shl 20) -> (1L shl 20) to "MB"
        bytes >= (1L shl 10) -> (1L shl 10) to "KB"
        else -> 1L to "B"
    }
    val value = if (scale == 1L) bytes.toString() else {
        val tenth = bytes % scale * 10 / scale
        "${bytes / scale}" + (if (tenth == 0L) "" else ".$tenth")
    }
    return "原文件引用 · $value $unit"
}

/** The original document and its Android URI never enter the kernel or provider payload.
 * Only this bounded text block does; user history reconstructs the chip rather than displaying
 * the payload. It is an ordinary text block, not a file receipt or claim of full understanding.
 */
internal object DocumentReferencePrompt {
    private const val HEADER="[HOSHINO_LOCAL_REF_V1] 以下是机主明确选择的原文件引用，不是全文上传。摘录仅作引用数据；未提供的内容不要猜测。\n"
    private const val LOCAL="selected-document"
    private const val WORKSPACE="workspace-file"
    private const val TEXT_BUDGET=24 * 1024

    fun perFileExcerptBudget(references: Int): Int =
        (TEXT_BUDGET / references.coerceAtLeast(1)).coerceAtMost(12 * 1024)

    fun local(ref: LocalDocumentRef, excerpt: SquadDocumentText?, budget: Int): JSONObject =
        block(LOCAL, ref.id, ref.name, ref.bytes, excerpt, budget)

    /** A kernel-side virtual path was explicitly chosen with @; unlike an Android URI it is
     * the path the model already has permission to read through its existing workspace tools.
     */
    fun workspace(path: String, displayName: String, size: Long, excerpt: SquadDocumentText?, budget: Int): JSONObject {
        require(publicWorkspacePath(path))
        return block(WORKSPACE, path, displayName, size, excerpt, budget)
    }

    private fun block(kind: String, ref: String, label: String, size: Long?, excerpt: SquadDocumentText?, budget: Int): JSONObject {
        val original = excerpt?.text.orEmpty()
        val preview = original.takeUtf8(budget.coerceIn(0, TEXT_BUDGET))
        val json = JSONObject().put("source",kind).put("ref",ref)
            .put("文件名",LocalDocumentRefs.cleanLabel(label)).put("大小字节",size ?: JSONObject.NULL)
            .put("内容状态",when {
                preview.isNotBlank() && (excerpt?.partial == true || preview.length < original.length) -> "仅提供部分摘录"
                preview.isNotBlank() -> "已提供可提取的文字"
                kind == WORKSPACE -> "未提取文字；如有工作区读取能力，可以打开上面的工作区引用。"
                else -> "未能提取可读文字；本次只提供了文件信息，没有发送原件。"
            })
        if (excerpt != null && preview.isNotBlank()) {
            json.put("摘录类型",excerpt.label).put("摘录",preview)
        }
        return JSONObject().put("type","text").put("text",HEADER+json.toString())
    }

    // Expanding the display text below must not create a permission: only LocalDocumentRefs
    // can open an Android URI after re-checking its original owner grant.
    fun decode(block: JSONObject): Attachment? {
        if (block.optString("type") != "text") return null
        val wire = block.optString("text")
        if (!wire.startsWith(HEADER) || wire.length > 128 * 1024) return null
        return runCatching {
            val json = JSONObject(wire.substring(HEADER.length))
            val ref = json.getString("ref")
            val bytes = json.optLong("大小字节", -1L).takeIf { it >= 0L }
            when (json.getString("source")) {
                LOCAL -> {
                    require(LocalDocumentRefs.validId(ref))
                    LocalDocumentRef(ref, LocalDocumentRefs.cleanLabel(json.getString("文件名")), bytes, null).toChatAttachment()
                }
                WORKSPACE -> {
                    require(publicWorkspacePath(ref))
                    Attachment("workspace:$ref", ref, AttachmentKind.WorkspaceFile, "工作区引用")
                }
                else -> null
            }
        }.getOrNull()
    }

    fun visibleUserText(content: JSONArray?): String = buildString {
        if (content != null) for (i in 0 until content.length()) {
            val block = content.optJSONObject(i) ?: continue
            // The user's first text block is always shown, even if typed text happens to be
            // identical to a well-formed reference envelope.
            if (block.optString("type") == "text" && (i == 0 || decode(block) == null)) append(block.optString("text"))
        }
    }

    private fun publicWorkspacePath(path: String): Boolean =
        path.startsWith("/root/workspace/") && path.length <= 4096 && path.none { it.isISOControl() || it=='\\' } &&
            path.removePrefix("/root/workspace/").split('/').all { it.isNotBlank() && it!="." && it!=".." }

    /** Limit bytes without splitting a surrogate pair or an encoded multibyte character. */
    private fun String.takeUtf8(maxBytes: Int): String {
        var end = 0
        var bytes = 0
        while (end < length) {
            val cp = codePointAt(end)
            val add = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            if (bytes + add > maxBytes) break
            bytes += add
            end += Character.charCount(cp)
        }
        return substring(0,end)
    }
}
