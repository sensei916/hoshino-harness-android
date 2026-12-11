package app.hoshino.harness.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SquadTurnReceiptTest {
    private fun event(seq: Int, type: String, data: JSONObject) =
        JSONObject().put("seq", seq).put("type", type).put("data", data)
    private fun start(seq: Int, id: Long) = event(seq,"turn/start",JSONObject().put("turn",id))
    private fun end(seq: Int, id: Long, why: String) =
        event(seq,"turn/end",JSONObject().put("turn",id).put("reason",JSONObject().put("kind",why)))
    private fun message(seq: Int) = event(seq,"assistant/message",JSONObject().put("message",JSONObject()
        .put("content", JSONArray().put(JSONObject().put("type","reasoning").put("text","never public"))
            .put(JSONObject().put("type","text").put("text","可以交接")))))

    @Test fun requiresExactDurableEndAndKeepsOnlyPublicText() {
        val pair=listOf(start(8,14),message(9))
        assertNull(recoverSquadTurn(pair,"e:8"))
        assertNull(recoverSquadTurn(pair+end(10,15,"completed"),"e:8"))
        assertNull(recoverSquadTurn(pair+end(10,14,"completed"),"e:6"))
        assertNull(recoverSquadTurn(pair+listOf(start(10,15),end(11,15,"completed")),"e:8"))
        assertEquals(SquadTurnReceipt("可以交接",false,null),recoverSquadTurn(pair+end(10,14,"completed"),"e:8"))
        assertTrue(recoverSquadTurn(pair+end(10,14,"aborted"),"e:8")!!.cancelled)
        assertNotNull(recoverSquadTurn(pair+end(10,14,"error"),"e:8")!!.failure)
    }
    @Test fun liveAndSnapshotLateEndsDoNotTerminateNewerMemberTurn() {
        val fence = SquadTurnBoundary()
        fun data(e:JSONObject)=e.getJSONObject("data")
        assertTrue(fence.start(100,data(start(100,8))))
        assertEquals("e:100",fence.end(106,data(end(106,8,"completed"))))
        assertTrue(fence.start(110,data(start(110,9))))
        assertFalse(fence.start(100,data(start(100,8))))       // stale replayed start
        assertNull(fence.end(111,data(end(111,8,"completed")))) // late old end
        assertNull(fence.end(109,data(end(109,9,"completed")))) // impossible event order
        assertNull(fence.end(112, JSONObject().put("turn",9))) // no reason, not success
        assertNull(fence.end(113, data(end(113,9,"completed")).put("turn",9.5)))
        assertEquals("e:110",fence.end(114,data(end(114,9,"completed"))))
        assertNull(fence.end(114,data(end(114,9,"completed"))))
        assertTrue(fence.start(120,data(start(120,10))))
        assertEquals("e:120",fence.end(121,data(end(121,10,"interrupted"))))
    }
    @Test fun durableNonSuccessReasonsRemainFailuresNotDeliveries() {
        val base=listOf(start(8,14),message(9))
        assertNotNull(recoverSquadTurn(base+end(10,14,"max-tokens"),"e:8")?.failure)
        assertNotNull(recoverSquadTurn(base+end(10,14,"interrupted"),"e:8")?.failure)
        assertNull(recoverSquadTurn(base+end(10,14,""),"e:8"))
    }

}
