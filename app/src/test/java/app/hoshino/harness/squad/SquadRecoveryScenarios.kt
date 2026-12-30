package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SquadTurnReceipt
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import app.hoshino.harness.squad.SquadEngineStabilityTest.Fixture

internal fun SquadEngineStabilityTest.scenarioMemberMetadataFailureDoesNotCancelSiblingOrTriggerRetry() = runBlocking {
    val host=Fixture()
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"metadata")),host,scope)
        val room=engine.create("配置",listOf(a,b),RoomMode.Brainstorm,rounds=2)
        host.brokenEfforts=setOf(a.model.providerId)
        engine.submit(room,"一起看",emptySet())
        val done=settled(engine)
        assertEquals(listOf(b.model,b.model),host.requests.map{it.model})
        assertEquals(listOf(RoomStepStatus.Blocked,RoomStepStatus.Responded,RoomStepStatus.Blocked,RoomStepStatus.Responded),
            done.steps.map{it.status})
        assertTrue(done.steps.first().detail.contains("模型配置"))
        assertFalse(done.lines.any { "fixture raw" in it.body })
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioMissingPlannerCannotSilenceHealthyWorkersOrBeSilentlyRetriedForSynthesis() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { if(it.model==a.model) {
        start(it); finish(it,failed="本轮规划没有完成")
    } else succeed(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"no-lead")),host,scope)
        val room=engine.create("主持缺席",seats,RoomMode.Managed)
        engine.submit(room,"怎样让群聊更协调",emptySet())
        val done=settled(engine)
        assertEquals(listOf(RoomStepStatus.Blocked,RoomStepStatus.Responded,RoomStepStatus.Responded,
            RoomStepStatus.Responded,RoomStepStatus.Blocked),done.steps.map{it.status})
        assertEquals(1,host.requests.count{it.model==a.model})
        assertEquals(4,host.requests.size)
        for (model in listOf(b.model,c.model)) {
            val req=JSONObject(host.requests.single { it.model==model }.body.substringAfterLast("\n"))
            assertTrue(req.getString("分工依据").contains("主持未能交接"))
            assertEquals("怎样让群聊更协调",req.getString("用户需求"))
            assertEquals(0,req.getJSONArray("本轮已确认交接").length())
        }
        val review=JSONObject(host.requests.single{it.model==d.model}.body.substringAfterLast("\n"))
        assertEquals(2,review.getJSONArray("本轮已确认交接").length())
        assertTrue(done.steps[1].detail.contains("独立回复"))
        assertTrue(host.stops.isEmpty())
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioBusyContinuationsKeepUserAndEachCurrentVoiceButNoOtherRoomOrUnfinishedText() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val file=SquadStore(File(folder.root,"carry"))
    val fifth=RoomMember(Seat("e","文案","writer"),ModelRef("e-provider","model"),ReasoningEffort.High,brief="个人职责保密标记")
    val members=seats+fifth
    val filename=app.hoshino.harness.squad.SquadFileInfo("ref","预算表.xlsx",17,true,"document")
    val input=RoomLine("q",null,"上一轮原始约束是四天交付",1L,files=listOf(filename))
    val posts=List(10) { i ->
        val member=members[i%members.size]
        RoomLine("r$i",member.seat.id,"已确认观点-$i",2L+i)
    }
    val local=SquadRoom("room","本群",members,RoomMode.Managed,lines=listOf(input)+posts+
        listOf(RoomLine("err",a.seat.id,"中断标记绝不能传递",99L,interrupted=true),
            RoomLine("n",null,"管理记录不进模型",100L,note=true)))
    val other=local.copy(id="other",title="另一个群",lines=listOf(RoomLine("z",null,"其他群机密标记",1L)))
    file.write(listOf(local,other))
    val host=Fixture()
    try {
        val engine=SquadEngine(file,host,scope)
        engine.submit(local.id,"现在按上次计划做",emptySet())
        withTimeout(5000){engine.rooms.first{rooms->rooms.first{it.id==local.id}.lines.lastOrNull()?.body?.startsWith("讨论已结束")==true}}
        val request=host.requests.first().body
        val first=JSONObject(request.substringAfterLast("\n"))
        val previous=first.getJSONArray("此前群内公开发言（旧任务，不是当前请求）")
        assertTrue(previous.length()<=8)
        assertTrue(previous.getJSONObject(0).getString("公开内容节选").contains("四天交付"))
        assertTrue(previous.getJSONObject(0).getJSONArray("上次附件（仅文件名）").toString().contains("预算表.xlsx"))
        (5..9).forEach { assertTrue(previous.toString().contains("已确认观点-$it")) }
        val roster=first.getJSONArray("本次协作成员与分工")
        assertEquals(members.map{it.seat.name},(0 until roster.length()).map{roster.getJSONObject(it).getString("成员")})
        assertEquals(listOf("拆解","汇总"),roster.getJSONObject(0).getJSONArray("本轮环节").let { listOf(it.getString(0),it.getString(1)) })
        assertFalse(request.contains("其他群机密标记"))
        assertFalse(request.contains("中断标记绝不能传递"))
        assertFalse(request.contains("管理记录不进模型"))
        assertFalse(request.contains("个人职责保密标记"))
        assertEquals("现在按上次计划做",first.getString("用户需求"))
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioShortDisconnectRejoinsTheOriginalTurnAndReplacesPartialFromItsDurableRecord() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"short-drop")),host,scope,reconnectGrace=2000)
        val room=engine.create("短时掉线",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"你好",setOf(a.seat.id))
        val live=withTimeout(5000){host.ready.first { it.isNotEmpty() }.single()}
        val key=live.session to live.turn
        host.events.emit(HarnessEvent.AssistantDelta(live.session,live.turn,"前段"))
        withTimeout(5000){engine.streaming.first { it[room]?.singleOrNull()?.body=="前段" }}
        assertEquals("正在回复",engine.rooms.value.single().steps.single().detail)
        host.receipts[live.session to "old"]=SquadTurnReceipt("旧轮错误正文",false,null)
        // This is the value NativeKernel actually publishes for a socket reconnect.
        host.connectionState.value=ConnectionState.Connecting
        assertEquals(key,withTimeout(5000){host.receiptChecks.receive()})
        host.connectionState.value=ConnectionState.Connected
        assertEquals(key,withTimeout(5000){host.receiptChecks.receive()})
        host.events.emit(HarnessEvent.TurnFinished(live.session,"old",false,replayed=true))
        host.events.emit(HarnessEvent.AssistantDelta(live.session,live.turn,"尾段"))
        host.receipts[key]=SquadTurnReceipt("前段、中间缺的一段、尾段",false,null)
        host.finish(live,reconnected=true)
        val done=settled(engine)
        assertEquals("前段、中间缺的一段、尾段",done.lines.single{it.member!=null}.body)
        assertEquals(RoomStepStatus.Responded,done.steps.single().status)
        assertEquals(1,host.requests.size)
        assertTrue(host.stops.isEmpty())
        assertEquals(1,host.opened.size)
    } finally { scope.cancel() }
}

internal fun SquadEngineStabilityTest.scenarioMatchingEndAfterGapWithoutFullReceiptNeverPromotesPartialToHandoff() = runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    val host=Fixture { start(it) }
    try {
        val engine=SquadEngine(SquadStore(File(folder.root,"gap-no-receipt")),host,scope,reconnectGrace=2000)
        val room=engine.create("接回但无法还原",listOf(a,b),RoomMode.Mention)
        engine.submit(room,"你好",setOf(a.seat.id))
        val live=withTimeout(5000){host.ready.first { it.isNotEmpty() }.single()}
        host.events.emit(HarnessEvent.AssistantDelta(live.session,live.turn,"半截正文"))
        withTimeout(5000){engine.streaming.first { it[room]?.singleOrNull()?.body=="半截正文" }}
        host.connectionState.value=ConnectionState.Disconnected
        withTimeout(5000){host.receiptChecks.receive()}
        host.connectionState.value=ConnectionState.Connected
        withTimeout(5000){host.receiptChecks.receive()}
        host.finish(live,reconnected=true)
        val done=settled(engine)
        assertEquals(RoomStepStatus.Blocked,done.steps.single().status)
        assertTrue(done.steps.single().detail.contains("完整正文"))
        assertNull(done.members.first().session)
        assertEquals("半截正文",done.lines.single{it.interrupted}.body)
        assertEquals(1,host.requests.size)
    } finally { scope.cancel() }
}
