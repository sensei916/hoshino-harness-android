package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.SquadTurnReceipt
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import app.hoshino.harness.squad.SquadEngineStabilityTest.Fixture

internal fun SquadEngineStabilityTest.scenarioOneDisabledMemberDoesNotPreventOtherExplicitMentionsAndNeverRoutesElsewhere() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture()
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"disabled")),host,scope)
        val room=engine.create("多点名",listOf(a,b),RoomMode.Mention)
        host.disabled=setOf(a.model.providerId)
        engine.submit(room,"请分别检查",setOf(a.seat.id,b.seat.id))
        val ended=settled(engine)
        assertEquals(listOf(b.model),host.requests.map{it.model})
        assertEquals(listOf(b.effort),host.requests.map{it.effort})
        assertEquals(listOf(RoomStepStatus.Blocked,RoomStepStatus.Responded),ended.steps.map{it.status})
        assertTrue(ended.steps.first().detail.contains("模型配置"))
        assertTrue(ended.steps.all { it.after.isEmpty() })
        assertFalse(ended.lines.joinToString { it.body }.contains("服务商"))
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioLocalConversationSetupFailureLeavesSiblingAndHealthyLaterVoiceIntact() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture()
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"local")),host,scope)
        val room=engine.create("讨论",listOf(a,b),RoomMode.Brainstorm,rounds=2)
        host.brokenOpen=setOf("群聊 · 计划")
        engine.submit(room,"分两轮讨论",emptySet())
        val ended=settled(engine)
        assertEquals(listOf(b.model,b.model),host.requests.map{it.model})
        assertEquals(listOf(RoomStepStatus.Blocked,RoomStepStatus.Responded,RoomStepStatus.Blocked,RoomStepStatus.Responded),
            ended.steps.map{it.status})
        assertTrue(ended.steps[0].detail.contains("本地成员会话"))
        assertTrue(ended.steps[2].detail.contains("不自动重试"))
        assertTrue(host.stops.isEmpty())
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioFailureTerminalIsNotTreatedAsSuccessEvenWithPublicPartialAndOtherBranchKeepsAnswering() = runBlocking {
    val host=Fixture {
        if(it.model==b.model){
            start(it)
            events.emit(HarnessEvent.AssistantDelta(it.session,it.turn,"只有第一段。"))
            finish(it, failed="模型服务报告限流")
        } else succeed(it)
    }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"managed")),host,scope)
        val room=engine.create("分工",seats,RoomMode.Managed)
        engine.submit(room,"把问题查清",emptySet())
        val ended=settled(engine)
        assertEquals(setOf(a.model,b.model,c.model,d.model),host.requests.map{it.model}.toSet())
        assertEquals(5,host.requests.size)
        assertEquals(listOf(RoomStepStatus.Responded,RoomStepStatus.Blocked,RoomStepStatus.Responded,
            RoomStepStatus.Responded,RoomStepStatus.Responded),ended.steps.map{it.status})
        assertTrue(ended.steps[1].detail.contains("模型服务报告限流"))
        val review=JSONObject(host.requests.single{it.model==d.model}.body.substringAfterLast("\n"))
        val confirmed=review.getJSONArray("本轮已确认交接")
        assertEquals("后端", confirmed.getJSONObject(1).getString("成员"))
        val missing=review.getJSONArray("本轮未完成环节")
        assertEquals("前端",missing.getJSONObject(0).getString("成员"))
        assertFalse(confirmed.toString().contains("只有第一段"))
        val synthesis=JSONObject(host.requests.last().body.substringAfterLast("\n"))
        assertTrue(synthesis.getJSONArray("本轮已确认交接").toString().contains("复核"))
        assertEquals("只有第一段。",ended.lines.single { it.member==b.seat.id && it.interrupted }.body)
        assertTrue(host.stops.isEmpty())
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioMissingStartIsReportedAsLocalEventsEvenAfterOtherMemberAlreadySucceeded() = runBlocking {
    val host=Fixture { if(it.model == b.model) succeed(it) else Unit }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"no-start")),host,scope,eventStartTimeout=350)
        val room=engine.create("本地订阅",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"检查",setOf(a.seat.id,b.seat.id))
        withTimeout(5000){engine.rooms.first{it.single().steps[1].status==RoomStepStatus.Responded}}
        val ended=settled(engine)
        assertTrue(ended.steps[0].detail.contains("本地轮次开始事件"))
        assertFalse(ended.steps[0].detail.contains("服务商"))
        val losing=host.requests.single{it.model==a.model}.session
        assertEquals(listOf(losing),host.stops)
        assertNull(ended.members.single{it.seat.id==a.seat.id}.session)
        assertEquals(2,host.requests.size)
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioRouteToExpiredSessionNeverRetriesButAFutureExplicitSendCanCreateFreshSession() = runBlocking {
    val host=Fixture()
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"expired")),host,scope)
        val room=engine.create("旧会话",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"第一次",setOf(a.seat.id))
        settled(engine)
        val retired=host.requests.single().session
        synchronized(host.lastExpiredSessions){host.lastExpiredSessions.add(retired)}
        engine.submit(room,"第二次",setOf(a.seat.id))
        val failed=settled(engine)
        assertEquals(2,host.requests.size)
        assertNull(failed.members.first().session)
        assertTrue(failed.steps.single().detail.contains("本地成员会话"))
        assertFalse(failed.lines.joinToString { it.body }.contains("fixture private"))
        engine.submit(room,"第三次",setOf(a.seat.id))
        settled(engine)
        assertEquals(3,host.requests.size)
        assertNotEquals(retired,host.requests.last().session)
        assertTrue(host.requests.all{it.model==a.model})
        assertTrue(host.stops.isEmpty())
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioReconnectSnapshotCanSettleOnlyExactTurnAndCancellationDoesNotSteerOrReplay() = runBlocking {
    val host=Fixture {
        events.emit(HarnessEvent.TurnStarted(it.session,"stale",replayed=true))
        events.emit(HarnessEvent.AssistantDelta(it.session,"stale","wrong turn"))
        events.emit(HarnessEvent.TurnFinished(it.session,"stale",false,replayed=true))
        start(it)
    }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"reconnected")),host,scope)
        val room=engine.create("重连",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"第一次",setOf(a.seat.id))
        val first=withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        host.events.emit(HarnessEvent.AssistantDelta(first.session,first.turn,"本轮正文"))
        withTimeout(5000){engine.streaming.first{it[room]?.singleOrNull()?.body=="本轮正文"}}
        host.finish(first,reconnected=true)
        assertEquals("本轮正文",settled(engine).lines.single{it.member!=null}.body)
        engine.submit(room,"下一轮",setOf(a.seat.id))
        val second=withTimeout(5000){host.ready.first{it.size==2}.last()}
        host.events.emit(HarnessEvent.AssistantDelta(second.session,second.turn,"停止前正文"))
        withTimeout(5000){engine.streaming.first{it[room]?.singleOrNull()?.body=="停止前正文"}}
        engine.pause(room)
        assertTrue(runCatching { engine.submit(room,"插话",setOf(a.seat.id)) }.isFailure)
        val paused=engine.rooms.value.single()
        assertTrue(paused.paused)
        assertEquals("停止前正文",paused.lines.single { it.interrupted }.body)
        assertNull(paused.members.first().session)
        assertEquals(listOf(first.session),host.stops)
        assertTrue(host.steers.isEmpty())
        engine.resume(room)
        assertEquals(2,host.requests.size)
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioRealLocalDisconnectIsNotAnUpstreamErrorAndReconnectDoesNotResend() = runBlocking {
    val host=Fixture { start(it) }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try{
        val engine=SquadEngine(SquadStore(File(folder.root,"link")),host,scope,reconnectGrace=100)
        val room=engine.create("本机掉线",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"检查掉线",setOf(a.seat.id))
        val inFlight=withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        host.events.emit(HarnessEvent.AssistantDelta(inFlight.session,inFlight.turn,"只收到这里"))
        withTimeout(5000){engine.streaming.first{it[room]?.singleOrNull()?.body=="只收到这里"}}
        host.connectionState.value=ConnectionState.Disconnected
        val ended=settled(engine)
        assertTrue(ended.steps.single().detail.contains("本地内核连接断开"))
        assertFalse(ended.steps.single().detail.contains("服务商"))
        assertNull(ended.members.first().session)
        assertEquals("只收到这里",ended.lines.single { it.interrupted }.body)
        assertEquals(listOf(inFlight.session),host.stops)
        host.connectionState.value=ConnectionState.Connected
        assertEquals(1,host.requests.size)
    }finally{scope.cancel()}
}

internal fun SquadEngineStabilityTest.scenarioActiveStreamIsNotLimitedToOneSilenceWindowAndRecoversOnlyExactObservedTurn() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"recover")),host,scope,turnTimeout=950)
        val room=engine.create("回复找回",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"生成网页",setOf(a.seat.id))
        val sending=withTimeout(5000){host.ready.first{it.isNotEmpty()}.single()}
        repeat(4) {
            delay(360)
            host.events.emit(HarnessEvent.AssistantDelta(sending.session,sending.turn,"片段"))
        }
        assertEquals(RoomStepStatus.Running,engine.rooms.value.single().steps.single().status)
        host.receipts[sending.session to "old-turn"]=SquadTurnReceipt("上一轮不是这里",false,null)
        host.receipts[sending.session to sending.turn]=SquadTurnReceipt("本轮已写入日志的完整正文",false,null)
        val ended=settled(engine)
        assertEquals(RoomStepStatus.Responded,ended.steps.single().status)
        assertEquals("本轮已写入日志的完整正文",ended.lines.single{it.member==a.seat.id}.body)
        assertFalse(ended.lines.any{it.interrupted})
        assertEquals(1,host.requests.size)
        assertTrue(host.stops.isEmpty())
        engine.submit(room,"根据刚才的结论接着说",setOf(a.seat.id))
        withTimeout(5000){host.ready.first{it.size==2}}
        assertTrue(host.requests.last().body.contains("本轮已写入日志的完整正文"))
        assertTrue(host.requests.last().body.contains("此前群内公开发言"))
    } finally { scope.cancel() }
}
