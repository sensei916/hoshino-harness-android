package app.hoshino.harness.ui.squad

import org.junit.Assert.*
import org.junit.Test

class SquadPresentationTest {
    private val models=listOf(SquadModelChoice("p1:m","M","P1",listOf("high","max")),SquadModelChoice("p2:m","M","P2"))
    private val seats=listOf(SquadMemberSpec("u1","前端","frontend","p1:m","max"),SquadMemberSpec("u2","前端甲","qa","p2:m"))
    @Test fun onlyAllocatedModelsEffortsToolsAndUniqueHandles() {
        assertNull(validateSquad("安卓协同",seats,models,emptyList()))
        assertNotNull(validateSquad("安卓协同",seats,emptyList(),emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0]),models,emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0],seats[1].copy(modelId="p3:m")),models,emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0],seats[1].copy(name="前端")),models,emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0],seats[1].copy(name="QA@他")),models,emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0],seats[1].copy(effort="max")),models,emptyList()))
        assertNotNull(validateSquad("安卓协同",listOf(seats[0],seats[1].copy(tools=listOf("other"))),models,listOf("read")))
    }
    @Test fun mentionsHandleBoundariesFullwidthMultipleDedupAndEmail() {
        val text="dev@前端.example 交给＠前端甲，@前端：补充。@前端，另一个 @前端乙 不在名单"
        assertEquals(listOf("u2","u1"),mentionedMembers(text,seats))
        assertEquals(2..4,mentionRange("请 ＠前端 后续",5));assertNull(mentionRange("a@host",6))
        assertEquals("dev@前端.example 交给＠前端甲，：补充。，另一个 @前端乙 不在名单",removeMemberMention(text,"前端"))
    }
    @Test fun neverOpenUrlsTraversalAndNeverMakeMissingEvidenceGreen(){
        listOf(null,"","file:///x","https://example.test","../a","/private/a","a/../../b","a\\b","%2e%2e/a","x\u0000y").forEach{assertNull(safeArtifactPath(it))}
        assertEquals("web/evidence/mobile.png",safeArtifactPath("web/evidence/mobile.png"))
        val task=SquadTask("t","核对","u1",SquadStage.PASS)
        assertFalse(task.hasReceipt());assertFalse(task.copy(evidence=listOf(SquadEvidence("截图","", "../bad"))).hasReceipt())
        assertTrue(task.copy(evidence=listOf(SquadEvidence("本轮构建","退出码 0"))).hasReceipt())
    }
    @Test fun publicTimelineDropsTaggedPrivateReasoningIncludingUnclosed(){
        assertEquals("已完成",publicSquadText("<think>private</think>已完成"))
        assertEquals("可见",publicSquadText("可见<analysis>not public"))
        assertEquals("",publicSquadText("<thinking>private</thinking>"))
    }
    @Test fun allTemplatesHave2To5IndependentRolesAndNoExtraTools(){
        squadTemplates.forEach {
            val members=it.members(models);assertTrue(members.size in 2..5);assertEquals(members.size,members.map{m->m.id}.distinct().size)
            assertNull(validateSquad("模板",members,models,emptyList()));assertTrue(members.all{m->m.tools.isEmpty()})
        }
        assertTrue(squadTemplates.first().members(emptyList()).all{it.modelId==""})
    }
}
