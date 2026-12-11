package app.hoshino.harness.core

import app.hoshino.harness.ui.squad.SquadDocumentText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DocumentReferencePromptTest {
    private val id = "36a65112-f1da-4586-82a6-fca748b541f7"

    @Test fun tinyPromptNeverIncludesAndroidUriOrRequiresUploadingAHugeDocument() {
        val giant=LocalDocumentRef(id,"素材归档.zip",Long.MAX_VALUE,"application/zip")
        val block=DocumentReferencePrompt.local(giant,null,budget=4096)
        assertEquals("text",block.getString("type"))
        val wire=block.getString("text")
        assertTrue(wire.contains("没有发送原件"))
        assertTrue(wire.contains(Long.MAX_VALUE.toString()))
        assertFalse(wire.contains("content://"))
        assertFalse(block.has("receiptId"))
        assertFalse(block.has("data"))
        val a=DocumentReferencePrompt.decode(block)!!
        assertEquals("docref:$id",a.id)
        assertEquals(AttachmentKind.File,a.kind)
        assertTrue(a.sizeLabel.startsWith("原文件引用"))
    }

    @Test fun excerptIsUtf8BoundedAndHistoryShowsOnlyActualTypedText() {
        val original="海𠮷🙂".repeat(1000)
        val ref=LocalDocumentRef(id,"读我.md",null,"text/markdown")
        val block=DocumentReferencePrompt.local(ref,SquadDocumentText(original,false,"文本"),budget=17)
        val body=JSONObject(block.getString("text").substringAfter('\n'))
        val excerpt=body.getString("摘录")
        assertEquals("海𠮷🙂海",excerpt)
        assertTrue(excerpt.toByteArray().size <= 17)
        assertEquals("仅提供部分摘录",body.getString("内容状态"))
        assertEquals("帮我看",DocumentReferencePrompt.visibleUserText(JSONArray()
            .put(JSONObject().put("type","text").put("text","帮我看")).put(block)))
        assertEquals(block.getString("text"),DocumentReferencePrompt.visibleUserText(JSONArray().put(block)))
        assertTrue(DocumentReferencePrompt.perFileExcerptBudget(9)*9<=24*1024)
    }

    @Test fun workspaceUsesOnlyLogicalPathAndRejectsOutsideOrTraversal() {
        val path="/root/workspace/原件/notes.txt"
        val block=DocumentReferencePrompt.workspace(path,"notes.txt",10,
            SquadDocumentText("内容",false,"文本"),1024)
        val ref=DocumentReferencePrompt.decode(block)!!
        assertEquals(AttachmentKind.WorkspaceFile,ref.kind)
        assertEquals(path,ref.name)
        assertTrue(runCatching { DocumentReferencePrompt.workspace("/data/local/private","x",9,null,100) }.isFailure)
        assertTrue(runCatching { DocumentReferencePrompt.workspace("/root/workspace/../private","x",9,null,100) }.isFailure)
    }
}
