package app.hoshino.harness.squad

import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import org.junit.Assert.*
import org.junit.Test

class SquadRoomProjectionTest {
    @Test fun thirtyFramesTouchOnlyLiveRowsAndEditsStillInvalidate() {
        val members=(1..5).map{RoomMember(Seat("m$it","成员$it","职责"),ModelRef("p","m"),ReasoningEffort.Off)}
        val rooms=(1..12).map { n ->
            val lines=(1..60).map{RoomLine("r$n-$it","m1","历史消息 $it",it.toLong())}
            SquadRoom("room$n","群 $n",members,RoomMode.Brainstorm,lines=lines)
        }
        val projection=SquadRoomProjection();val version=Any();var resolves=0
        fun model(m: ModelRef):String { resolves++; return m.modelId }
        var uncachedResolves=0
        fun priorFrame(live: Map<String,List<RoomLine>>) = rooms.map { room ->
            presentSquadRoom(room,live[room.id].orEmpty()) { ref -> uncachedResolves++; ref.modelId }
        }
        val base=projection.rooms(rooms,emptyMap(),version,::model)
        assertEquals(priorFrame(emptyMap()),base)
        assertEquals(60,resolves)
        repeat(30){ frame ->
            val line=RoomLine("typing","m2","收到的片段 $frame",61)
            val live=mapOf("room1" to listOf(line))
            val next=projection.rooms(rooms,live,version,::model)
            assertEquals(priorFrame(live),next)
            for(i in 1..11)assertSame(base[i],next[i])
            assertSame(base[0].members,next[0].members)
            assertSame(base[0].posts[30],next[0].posts[30])
            assertEquals("收到的片段 $frame",next[0].posts.last().text)
            assertTrue(next[0].posts.last().streaming)
        }
        assertEquals(1860,uncachedResolves)  // initial frame plus 30 updates, 12 rooms × 5 seats
        assertEquals(60,resolves)
        val final=RoomLine("typing","m2","已完成",61)
        val edited=listOf(rooms[0].copy(lines=rooms[0].lines+final))+rooms.drop(1)
        val done=projection.rooms(edited,mapOf("room1" to listOf(final.copy(body="旧片段"))),version,::model)
        assertEquals(65,resolves);assertEquals(1,done[0].posts.count{it.id=="typing"})
        assertEquals("已完成",done[0].posts.last().text);assertFalse(done[0].posts.last().streaming)
        val remapped=projection.rooms(edited.drop(1),emptyMap(),Any()){"另一个模型"}
        assertEquals(11,remapped.size);assertTrue(remapped.all{r->r.members.all{it.spec.modelId=="另一个模型"}})
    }
}
