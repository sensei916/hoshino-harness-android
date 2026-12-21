package app.hoshino.harness.squad

import org.junit.Assert.*
import org.junit.Test

class SquadPlanTest {
    private val seats = listOf(Seat("lead","架构","lead"), Seat("ui","前端","frontend"),
        Seat("be","后端","backend"),Seat("qa","验收","qa"))

    @Test fun managedScheduleHasIndependentWorkersAndOrderedReview() {
        val p = SquadPlan.from("做页面",seats,emptySet(),RoomMode.Managed)
        assertEquals(listOf(listOf("lead"),listOf("ui","be"),listOf("qa"),listOf("lead")),p.batches.map{it.map{r->r.seat.id}})
        assertEquals(listOf(RoundRole.Plan,RoundRole.Draft,RoundRole.Draft,RoundRole.Critique,RoundRole.Synthesis),p.rounds.map{it.phase})
        assertEquals(p.rounds.size,p.rounds.map{it.id}.distinct().size)
    }

    @Test fun mentionsAreExactBoundedAndRespectOrder() {
        val s = SquadPlan.from("给 @后端 ，再给 @前端 看，@架构组 不叫",seats,emptySet(),RoomMode.Managed)
        assertEquals(listOf("ui","be"),s.rounds.map{it.seat.id})
        assertTrue(s.rounds.all{it.phase==RoundRole.Directed})
        assertEquals(listOf("qa"),SquadPlan.from("无需发给所有人",seats,setOf("qa"),RoomMode.Mention).rounds.map{it.seat.id})
        assertThrows(IllegalStateException::class.java) { SquadPlan.from("无点名",seats,emptySet(),RoomMode.Mention) }
        assertThrows(IllegalArgumentException::class.java) { SquadPlan.from("未知 ID",seats,setOf("unlisted"),RoomMode.Managed) }
    }

    @Test fun discussionRunsOneOrTwoOrderedRoundsAndNeverMoreThanTen() {
        assertEquals(4,SquadPlan.from("讨论",seats,emptySet(),RoomMode.Brainstorm,1).rounds.size)
        assertEquals(8,SquadPlan.from("讨论",seats,emptySet(),RoomMode.Brainstorm,2).rounds.size)
        assertEquals(10,SquadPlan.from("讨论",seats+Seat("nr","观察","research"),emptySet(),RoomMode.Brainstorm).rounds.size)
        assertThrows(IllegalArgumentException::class.java) { SquadPlan.from("讨论",seats,emptySet(),RoomMode.Brainstorm,3) }
    }

    @Test fun twoPassDiscussionsKeepMemberBoundariesAndMentionsNeverJoinRelay() {
        val first = SquadPlan.from("讨论",seats,emptySet(),RoomMode.Brainstorm,1)
        assertTrue(first.requiredSteps().values.all { it.isEmpty() })
        val second = SquadPlan.from("讨论",seats,emptySet(),RoomMode.Brainstorm,2)
        for ((index, r) in second.rounds.drop(4).withIndex())
            assertEquals(listOf(second.rounds[index].id), second.requiredSteps().getValue(r.id))
        assertTrue(second.discussionFocus(second.rounds[4], true)!!.contains("第二次发言"))
        assertTrue(second.discussionFocus(second.rounds[1], false)!!.contains("只依据用户原题"))
        val explicit=SquadPlan.from("讨论",seats,setOf("ui"),RoomMode.Brainstorm,2)
        assertEquals("ui",explicit.rounds.single().seat.id)
        assertNull(explicit.discussionFocus(explicit.rounds.single(), false))
    }
}
