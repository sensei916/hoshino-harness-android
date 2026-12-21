package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SquadTurnReceipt
import app.hoshino.harness.ui.squad.SquadPhase
import org.json.JSONObject
import dev.hoshino.bridge.KernelRpcException
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk=[36])
class SquadEngineStabilityTest {
    @get:Rule val folder = TemporaryFolder()
    private val a = RoomMember(Seat("a","计划","plan"),ModelRef("a-provider","shared-model"),ReasoningEffort.Off)
    private val b = RoomMember(Seat("b","前端","frontend"),ModelRef("b-provider","shared-model"),ReasoningEffort.High)
    private val c = RoomMember(Seat("c","后端","backend"),ModelRef("c-provider","shared-model"),ReasoningEffort.Max)
    private val d = RoomMember(Seat("d","复核","qa"),ModelRef("d-provider","shared-model"),ReasoningEffort.High)
    private val seats = listOf(a,b,c,d)

    private data class Input(val session: String, val turn: String, val model: ModelRef, val effort: ReasoningEffort, val body: String)
    private class Fixture(
        val run: suspend Fixture.(Input) -> Unit = { succeed(it) },
    ) : SquadTransport {
        override val connectionState = MutableStateFlow(ConnectionState.Connected)
        override val connected get() = connectionState.value == ConnectionState.Connected
        override val events = MutableSharedFlow<HarnessEvent>(extraBufferCapacity = 64)
        @Volatile var disabled: Set<String> = emptySet()
        @Volatile var brokenEfforts: Set<String> = emptySet()
        @Volatile var brokenOpen: Set<String> = emptySet()
        val opened = CopyOnWriteArrayList<String>()
        private val next = AtomicInteger()
        val requests = CopyOnWriteArrayList<Input>()
        val stops = CopyOnWriteArrayList<String>()
        val receipts = java.util.concurrent.ConcurrentHashMap<Pair<String,String>, SquadTurnReceipt>()
        val receiptChecks = kotlinx.coroutines.channels.Channel<Pair<String,String>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val steers = CopyOnWriteArrayList<String>()
        val lastExpiredSessions = mutableSetOf<String>()
        val ready = MutableStateFlow<List<Input>>(emptyList())
        override fun effortChoices(model: ModelRef): List<String> {
            if (model.providerId in brokenEfforts) throw IllegalStateException("fixture raw metadata")
            return listOf("off","low","medium","high")
        }
        override fun available(model: ModelRef) = model.providerId !in disabled
        override suspend fun open(title: String): String {
            if(title in brokenOpen) throw SquadDispatchException(SquadDispatchStep.OpenSession,
                "本机没有建立成员会话。")
            val id="s-${next.incrementAndGet()}"
            opened += id
            return id
        }
        override suspend fun send(id: String, body: String, model: ModelRef, effort: SquadEffortDecision) {
            val input=Input(id,"turn-${next.incrementAndGet()}",model,effort.localLevel,body)
            requests += input
            if (synchronized(lastExpiredSessions) { id in lastExpiredSessions })
                throw KernelRpcException("session/not-found","fixture private message")
            run(input)
        }
        suspend fun start(i: Input) {
            events.emit(HarnessEvent.TurnStarted(i.session,i.turn))
            ready.update { it+i }
        }
        suspend fun finish(i: Input, failed: String? = null, reconnected: Boolean = false, cancelled: Boolean = false) {
            events.emit(HarnessEvent.TurnFinished(i.session,i.turn,cancelled,failure=failed,replayed=reconnected))
        }
        suspend fun succeed(i: Input) {
            start(i)
            events.emit(HarnessEvent.AssistantDelta(i.session,"${i.turn}:result","完成 ${i.model.providerId}"))
            finish(i)
        }
        override suspend fun steer(id: String, body: String) { steers+=id }
        override suspend fun stop(id: String) { stops+=id }
        override suspend fun recover(id: String, observedTurn: String): SquadTurnReceipt? {
            val receipt=receipts[id to observedTurn]
            receiptChecks.trySend(id to observedTurn)
            return receipt
        }
        override fun safeError(t: Throwable) = "RAW_PROVIDER_CREDENTIAL_CANARY"
    }

    private suspend fun settled(engine: SquadEngine): SquadRoom = withTimeout(5000) {
        engine.rooms.first { rooms -> rooms.single().lines.lastOrNull()?.let {
            it.note && (it.body.startsWith("讨论已结束") || it.body.startsWith("本次完成"))
        }==true }.single()
    }

    private fun view(engine: SquadEngine) = engine.rooms.value.single().let { room ->
        presentSquadRoom(room, engine.streaming.value[room.id].orEmpty()) { it.modelId }
    }

    @Test fun oneDisabledMemberDoesNotPreventOtherExplicitMentionsAndNeverRoutesElsewhere() = runBlocking {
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

    @Test fun localConversationSetupFailureLeavesSiblingAndHealthyLaterVoiceIntact() = runBlocking {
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

    @Test fun failureTerminalIsNotTreatedAsSuccessEvenWithPublicPartialAndOtherBranchKeepsAnswering() = runBlocking {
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

    @Test fun missingStartIsReportedAsLocalEventsEvenAfterOtherMemberAlreadySucceeded() = runBlocking {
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

    @Test fun routeToExpiredSessionNeverRetriesButAFutureExplicitSendCanCreateFreshSession() = runBlocking {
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

    @Test fun reconnectSnapshotCanSettleOnlyExactTurnAndCancellationDoesNotSteerOrReplay() = runBlocking {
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

    @Test fun realLocalDisconnectIsNotAnUpstreamErrorAndReconnectDoesNotResend() = runBlocking {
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

    @Test fun activeStreamIsNotLimitedToOneSilenceWindowAndRecoversOnlyExactObservedTurn() = runBlocking {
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

    @Test fun oneConfirmedOpeningThenTwoConcurrentDistinctResponses() = runBlocking {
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

    @Test fun failedOpeningCannotLeakHalfAnswerOrRetryOrSilenceOtherMembers() = runBlocking {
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

    @Test fun pausedOpeningNeverDispatchesFollowersAfterLateCompletion() = runBlocking {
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

    @Test fun slowOpeningReleasesLaneAndSecondPassRespondsWithoutWaitingOrReplaying() = runBlocking {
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

    @Test fun memberMetadataFailureDoesNotCancelSiblingOrTriggerRetry() = runBlocking {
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

    @Test fun missingPlannerCannotSilenceHealthyWorkersOrBeSilentlyRetriedForSynthesis() = runBlocking {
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

    @Test fun busyContinuationsKeepUserAndEachCurrentVoiceButNoOtherRoomOrUnfinishedText() = runBlocking {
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

    @Test fun shortDisconnectRejoinsTheOriginalTurnAndReplacesPartialFromItsDurableRecord() = runBlocking {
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

    @Test fun matchingEndAfterGapWithoutFullReceiptNeverPromotesPartialToHandoff() = runBlocking {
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
}
