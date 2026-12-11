package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.SquadFileInfo
import org.junit.Assert.*
import org.junit.Test

class SquadHandoffTest {
    @Test fun includesOnlyFinishedPublicMessagesAndAttachmentNames(){
        val room=SquadRoom("room","评审群",emptyList(),posts=listOf(
            SquadPost("1",SquadAuthor.USER,"请检查文件",files=listOf(SquadFileInfo("uuid","需求.md",700,true))),
            SquadPost("2",SquadAuthor.MEMBER,"<think>PRIVATE_TRACE</think>先测交易流程",interrupted=true),
            SquadPost("3",SquadAuthor.MEMBER,"STILL_STREAMING",streaming=true),
            SquadPost("4",SquadAuthor.SYSTEM,"INTERNAL_DIAGNOSTIC")))
        val text=requireNotNull(squadHandoffDraft(room))
        assertTrue(text.contains("需求.md"))
        assertTrue(text.contains("不传文件内容"))
        assertTrue(text.contains("先测交易流程"))
        assertTrue(text.contains("未完成"))
        assertFalse(text.contains("PRIVATE_TRACE"))
        assertFalse(text.contains("STILL_STREAMING"))
        assertFalse(text.contains("INTERNAL_DIAGNOSTIC"))
    }
}
