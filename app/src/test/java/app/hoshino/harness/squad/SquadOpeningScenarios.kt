package app.hoshino.harness.squad

import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.ui.squad.SquadPhase
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import app.hoshino.harness.squad.SquadEngineStabilityTest.Fixture
import app.hoshino.harness.squad.SquadEngineStabilityTest.Input

internal fun SquadEngineStabilityTest.scenarioOneConfirmedOpeningThenTwoConcurrentDistinctResponses() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val store=SquadStore(File(folder.root,"one-pass"))
        val engine=SquadEngine(store,host,scope)
        val room=engine.create("一轮讨论",seats,RoomMode.Brainstorm,rounds=1)
        engine.submit(room,"谈谈方案",emptySet())
        val lead=withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        host.events.emit(HarnessEvent.AssistantDelta(lead.session,lead.turn,"已确认的主张"))
        assertEquals(listOf(a.model),host.requests.map{it.model})
        val waiting = view(engine)
        assertEquals(listOf(SquadPhase.WORKING) + List(3) { SquadPhase.WAITING_FOR_OPENING },
            waiting.members.map { it.phase })
        assertTrue(waiting.tasks.drop(1).all { it.note == "等待「计划」结束开场" && it.dependencies.isEmpty() })
        // A restored process cannot claim that the old opener is still running.
        val restored = presentSquadRoom(store.read().single(),emptyList()) { it.modelId }
        assertFalse(restored.busy)
        assertTrue(restored.members.none { it.phase == SquadPhase.WAITING_FOR_OPENING })
        assertTrue(restored.tasks.none { it.note.contains("结束开场") })
        host.finish(lead)
        val responses=withTimeout(5000){host.ready.first{it.size==3}}.drop(1)
        assertEquals(2,responses.map{it.model}.toSet().size)
        assertFalse(responses.any{it.model==a.model})
        val afterOpening = view(engine)
        assertEquals(2,afterOpening.members.count { it.phase == SquadPhase.WORKING })
        assertEquals(1,afterOpening.members.count { it.phase == SquadPhase.QUEUED })
        assertTrue(afterOpening.members.none { it.phase == SquadPhase.WAITING_FOR_OPENING })
        assertTrue(afterOpening.tasks.none { it.note.contains("结束开场") })
        assertEquals(3,host.requests.size)
        val angles=responses.map { member ->
            val msg=JSONObject(member.body.substringAfterLast("\n"))
            val confirmed=msg.getJSONArray("本轮已确认交接")
            assertEquals(1,confirmed.length())
            assertTrue(confirmed.getJSONObject(0).getString("已确认的回复节选").contains("已确认的主张"))
            assertEquals(0,msg.getJSONArray("本轮未完成环节").length())
            msg.getString("本次发言重点")
        }
        assertEquals(2,angles.distinct().size)
        repeat(2) { index ->
            responses.forEach { member ->
                host.events.emit(HarnessEvent.AssistantDelta(member.session,member.turn,
                    "${member.model.providerId}-片段$index "))
            }
        }
        val live=withTimeout(5000){engine.streaming.first{ rooms ->
            rooms[room].orEmpty().count{it.body.contains("片段1")}==2
        }}.getValue(room)
        assertEquals(2,live.size)
        responses.forEach { member ->
            val seat=seats.single{it.model==member.model}.seat.id
            val body=live.single{it.member==seat}.body
            assertTrue(body.contains("${member.model.providerId}-片段0"))
            assertTrue(body.contains("${member.model.providerId}-片段1"))
            assertTrue(responses.filter{it.model!=member.model}.none{body.contains(it.model.providerId)})
        }
        responses.asReversed().forEach { host.finish(it) }
        val last = withTimeout(5000){host.ready.first{it.size==4}}.last()
        assertTrue(last.model !in responses.map{it.model} + a.model)
        val lastHandoff = JSONObject(last.body.substringAfterLast("\n")).getJSONArray("本轮已确认交接")
        assertTrue(lastHandoff.length() in 2..3)
        assertEquals(a.seat.name,lastHandoff.getJSONObject(0).getString("成员"))
        assertTrue(lastHandoff.toString().contains("片段1"))
        host.events.emit(HarnessEvent.AssistantDelta(last.session,last.turn,"最后一位补充"))
        host.finish(last)
        assertTrue(settled(engine).steps.all{it.status==RoomStepStatus.Responded})
        val persisted=store.read().single().lines.filter{it.member!=null}
        assertEquals(4,persisted.size)
        assertEquals(4,persisted.map{it.member}.distinct().size)
        assertEquals(4,host.requests.size)
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioFailedOpeningCannotLeakHalfAnswerOrRetryOrSilenceOtherMembers() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"no-opener")),host,scope)
        val room=engine.create("开场失败",seats,RoomMode.Brainstorm,rounds=1)
        engine.submit(room,"谈谈方案",emptySet())
        val lead = withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        assertEquals(3,view(engine).members.count { it.phase == SquadPhase.WAITING_FOR_OPENING })
        host.events.emit(HarnessEvent.AssistantDelta(lead.session,lead.turn,"临时片段不可进入接力"))
        host.finish(lead,failed="测试开场未完成")
        val firstFollowers = withTimeout(5000){host.ready.first{it.size==3}}.drop(1)
        val afterFailure = view(engine)
        assertEquals(SquadPhase.BLOCKED,afterFailure.members.first().phase)
        assertEquals(1,afterFailure.members.count { it.phase == SquadPhase.QUEUED })
        assertTrue(afterFailure.members.none { it.phase == SquadPhase.WAITING_FOR_OPENING })
        assertTrue(afterFailure.tasks.none { it.note.contains("结束开场") })
        suspend fun answer(input: Input) {
            host.events.emit(HarnessEvent.AssistantDelta(input.session,input.turn,"按原题回答"))
            host.finish(input)
        }
        firstFollowers.forEach { answer(it) }
        answer(withTimeout(5000){host.ready.first{it.size==4}}.last())
        val done=settled(engine)
        assertEquals(listOf(RoomStepStatus.Blocked)+List(3){RoomStepStatus.Responded},done.steps.map{it.status})
        assertEquals(4,host.requests.size)
        assertEquals(1,host.requests.count{it.model==a.model})
        for (request in host.requests.filter{it.model!=a.model}) {
            val msg=JSONObject(request.body.substringAfterLast("\n"))
            val confirmed=msg.getJSONArray("本轮已确认交接")
            assertEquals(a.seat.name,msg.getJSONArray("本轮未完成环节").getJSONObject(0).getString("成员"))
            assertFalse(msg.toString().contains("临时片段不可进入接力"))
            if (request in firstFollowers) {
                assertEquals(0,confirmed.length())
                assertTrue(msg.getString("本次发言重点").contains("只依据用户原题"))
            } else {
                assertTrue(confirmed.length() >= 1)
                assertTrue(confirmed.toString().contains("按原题回答"))
            }
        }
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioPausedOpeningNeverDispatchesFollowersAfterLateCompletion() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"paused-opener")),host,scope)
        val room=engine.create("暂停开场",seats,RoomMode.Brainstorm,rounds=1)
        engine.submit(room,"谈谈方案",emptySet())
        val lead=withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        assertEquals(3,view(engine).members.count { it.phase == SquadPhase.WAITING_FOR_OPENING })
        engine.pause(room)
        host.finish(lead)
        assertEquals(listOf(a.model),host.requests.map{it.model})
        assertTrue(engine.rooms.value.single().paused)
        assertTrue(engine.rooms.value.single().steps.all{it.status==RoomStepStatus.Cancelled})
        assertTrue(view(engine).members.all { it.phase == SquadPhase.PAUSED })
        assertTrue(view(engine).tasks.none { it.note.contains("结束开场") })
        engine.resume(room)
        assertTrue(view(engine).members.all { it.phase == SquadPhase.IDLE })
        assertEquals(1,host.requests.size)
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioSlowOpeningReleasesLaneAndSecondPassRespondsWithoutWaitingOrReplaying() = runBlocking {
    val host=Fixture { start(it) }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"slow-opening")),host,scope,discussionGrace=180)
        val room=engine.create("慢开场",listOf(a,b,c),RoomMode.Brainstorm,rounds=2)
        engine.submit(room,"台灯应该放哪边？",emptySet())
        val lead=withTimeout(5000){host.ready.first{it.isNotEmpty()}.first()}
        suspend fun next(count: Int)=withTimeout(5000){host.ready.first{it.size>=count}[count-1]}
        suspend fun reply(i: Input, text: String){
            host.events.emit(HarnessEvent.AssistantDelta(i.session,i.turn,text)); host.finish(i)
        }
        // The opener stays live throughout. A partial cannot become anyone else's context.
        host.events.emit(HarnessEvent.AssistantDelta(lead.session,lead.turn,"未完成的开场标记"))
        val b1=next(2)
        assertEquals(b.model,b1.model)
        assertFalse(b1.body.contains("未完成的开场标记"))
        assertEquals(2,host.requests.size)
        assertTrue(view(engine).members.none{it.phase==SquadPhase.WAITING_FOR_OPENING})
        reply(b1,"灯放左侧，不挡惯用右手。")
        val c1=next(3)
        assertEquals(c.model,c1.model)
        assertTrue(c1.body.contains("不挡惯用右手"))
        assertFalse(c1.body.contains("未完成的开场标记"))
        reply(c1,"如果惯用左手，摆到右侧。")
        val b2=next(4)
        assertEquals(b.model,b2.model)
        assertTrue(b2.body.contains("如果惯用左手"))
        assertTrue(b2.body.contains("这是你第二次发言"))
        reply(b2,"对，按惯用手调整。")
        val c2=next(5)
        assertEquals(c.model,c2.model)
        reply(c2,"光线从非惯用手一侧来。")
        host.finish(lead,failed="测试慢开场未完成")
        val roomDone=settled(engine)
        assertEquals(4,roomDone.steps.count{it.status==RoomStepStatus.Responded})
        assertEquals(2,roomDone.steps.count{it.status==RoomStepStatus.Blocked})
        assertEquals(1,host.requests.count{it.model==a.model})
        assertEquals(5,host.requests.size)
        assertTrue(host.steers.isEmpty())
    } finally { scope.cancel() }
}
