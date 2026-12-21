package app.hoshino.harness.squad

import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.Usage
import org.json.JSONObject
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
@Config(application = android.app.Application::class, sdk = [36])
class SquadEngineTest {
    @get:Rule val folder = TemporaryFolder()
    private val seats = listOf(RoomMember(Seat("ui","前端","frontend"),ModelRef("provider-a","model"),ReasoningEffort.Off),
        RoomMember(Seat("qa","验收","qa"),ModelRef("provider-b","model"),ReasoningEffort.High))

    private class SessionFixture(private val autoFinish: Boolean,private val vision:Boolean=false) : SquadTransport {
        override var connected = true
        override val events = MutableSharedFlow<HarnessEvent>(extraBufferCapacity = 64)
        val images = CopyOnWriteArrayList<Pair<ModelRef,List<app.hoshino.harness.squad.SquadFileInfo>>>()
        override fun canSee(model:ModelRef)=vision && model.providerId=="provider-b"
        override suspend fun sendVisual(id:String,body:String,model:ModelRef,effort:SquadEffortDecision,images:List<app.hoshino.harness.squad.SquadFileInfo>){
            this.images+=model to images
            send(id,body,model,effort)
        }
        val bodies = CopyOnWriteArrayList<String>()
        val opened = CopyOnWriteArrayList<String>()
        val owners=mutableSetOf<Pair<String,String>>()
        override suspend fun hasRenderedCard(session:String,call:String)=session to call in owners
        val requested = CopyOnWriteArrayList<Triple<String,ModelRef,SquadEffortDecision>>()
        val stopped = CopyOnWriteArrayList<String>()
        val steered = CopyOnWriteArrayList<String>()
        private val nextSession = AtomicInteger()
        private val nextTurn = AtomicInteger()
        private val ready = MutableStateFlow<Map<String, String>>(emptyMap())
        private val started = MutableStateFlow<List<Pair<String,String>>>(emptyList())
        suspend fun awaitCount(count:Int): Pair<String,String> = withTimeout(5000) { started.first { it.size >= count }[count-1] }
        suspend fun awaitStarted(): Pair<String, String> = withTimeout(5000) {
            ready.first { it.isNotEmpty() }.entries.single().let { it.key to it.value }
        }
        override fun available(model: ModelRef) = true
        override fun effortChoices(model: ModelRef) = listOf("off", "low", "medium", "high", "max")
        override suspend fun open(title: String) = "s${nextSession.getAndIncrement()}".also { opened += it }
        override suspend fun send(id: String, body: String, model: ModelRef, effort: SquadEffortDecision) {
            val number = "turn-${nextTurn.getAndIncrement()}"
            bodies.add(body)
            requested.add(Triple(id,model,effort))
            events.emit(HarnessEvent.TurnStarted(id, "prior", replayed = true))
            events.emit(HarnessEvent.AssistantDelta(id, "old", "old replay"))
            events.emit(HarnessEvent.TurnStarted(id, number))
            ready.update { it + (id to number) }
            started.value = started.value + (id to number)
            if (autoFinish) {
                events.emit(HarnessEvent.ThinkingDelta(id, "hidden", "private trace"))
                events.emit(HarnessEvent.AssistantDelta(id, "answer", "可展示的结论"))
                events.emit(HarnessEvent.UsageReported(id, number, Usage(2,3,0,0,100)))
                events.emit(HarnessEvent.TurnFinished(id,number,false))
            }
        }
        override suspend fun steer(id: String, body: String) { steered += id }
        override suspend fun stop(id: String) { stopped += id }
        override fun safeError(t: Throwable) = "fixture failure"
    }

    @Test fun distinctProviderRefsAndSessionsPersistWithNoPrivateTrace() = runBlocking {
        val f = File(folder.root,"rooms")
        val host = SessionFixture(true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = SquadEngine(SquadStore(f),host,scope)
            val id = engine.create("渲染计划",seats,RoomMode.Brainstorm,1)
            engine.submit(id,"提出不同的意见", emptySet())
            val room = withTimeout(5000) { engine.rooms.first { it.single().lines.any { l -> l.note } }.single() }
            assertEquals(setOf("provider-a","provider-b"),host.requested.map { it.second.providerId }.toSet())
            assertEquals(2,host.requested.map { it.first }.toSet().size)
            assertEquals(ReasoningEffort.High,host.requested.single{it.second.providerId=="provider-b"}.third.localLevel)
            assertEquals(listOf(5,5),room.lines.mapNotNull { it.sample })
            assertTrue(room.lines.none { it.body.contains("private trace") || it.body.contains("old replay") })
            assertEquals(room,SquadStore(f).read().single())
        } finally { scope.cancel() }
    }

    @Test fun groupCardBelongsToOneLiveMemberAndTextFallbackSurvivesReload()=runBlocking {
        val target=File(folder.root,"room-cards");val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(target),host,scope)
            val room=engine.create("现场",seats,RoomMode.Mention);engine.submit(room,"@前端 画图",emptySet())
            val (sid,turn)=host.awaitStarted()
            host.owners+=sid to "good";host.owners+="other" to "missing"
            suspend fun show(origin:String,id:String,call:String,replayed:Boolean=false) {
                host.events.emit(HarnessEvent.ToolCallStarted(origin,id,"render_interactive_ui","图表","{}",app.hoshino.harness.core.ToolKind.Generic,callId=call,recordedAt=if(replayed)42L else null))
                host.events.emit(HarnessEvent.ToolCallOutput(origin,id,"文字替代 "+call))
                host.events.emit(HarnessEvent.ToolCallFinished(origin,id,app.hoshino.harness.core.ToolStatus.Success))
            }
            show("other","foreign","good");show(sid,"old","good",true);show(sid,"row1","good");show(sid,"row2","missing")
            host.events.emit(HarnessEvent.AssistantDelta(sid,"answer","当前结果"))
            host.events.emit(HarnessEvent.TurnFinished(sid,turn,false))
            withTimeout(5000){engine.rooms.first{it.single().lines.any{line->line.note}}}
            val message=SquadStore(target).read().single().lines.single{it.member!=null}
            assertEquals(sid,message.cardSession);assertEquals(listOf("good"),message.cardCalls)
            assertTrue(message.body.contains("文字替代 missing"));assertFalse(message.body.contains("文字替代 good"))
        } finally {scope.cancel()}
    }
    @Test fun verifiedCardOnlyAnswerIsSuccessfulAndHandoffDoesNotIncludePrivatePayload()=runBlocking {
        val target=File(folder.root,"card-only");val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(target),host,scope)
            val room=engine.create("卡片",seats,RoomMode.Brainstorm,1)
            engine.submit(room,"做个可点的表格",emptySet())
            val (sid,turn)=host.awaitCount(1)
            host.owners+=sid to "private-card-id"
            host.events.emit(HarnessEvent.ToolCallStarted(sid,"row","render_interactive_ui","表格","{}",app.hoshino.harness.core.ToolKind.Generic,callId="private-card-id"))
            host.events.emit(HarnessEvent.ToolCallFinished(sid,"row",app.hoshino.harness.core.ToolStatus.Success))
            host.events.emit(HarnessEvent.TurnFinished(sid,turn,false))
            val (second,secondTurn)=host.awaitCount(2)
            val confirmed=JSONObject(host.bodies.last().substringAfterLast("\n")).getJSONArray("本轮已确认交接")
            assertEquals(1,confirmed.length())
            assertTrue(confirmed.toString().contains("互动卡片"))
            assertFalse(confirmed.toString().contains("private-card-id"))
            host.events.emit(HarnessEvent.AssistantDelta(second,"ok","已经看见"))
            host.events.emit(HarnessEvent.TurnFinished(second,secondTurn,false))
            val done=withTimeout(5000){engine.rooms.first{it.single().lines.lastOrNull()?.note==true}.single()}
            assertTrue(done.steps.all{it.status==RoomStepStatus.Responded})
            assertEquals(listOf("private-card-id"),SquadStore(target).read().single().lines.single{it.member=="ui"}.cardCalls)
        }finally{scope.cancel()}
    }
    @Test fun liveProfileEditsAreAtomicAndApplyOnlyAtNextDispatch() = runBlocking {
        val target = File(folder.root, "live-profiles")
        val host = SessionFixture(false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val engine = SquadEngine(SquadStore(target), host, scope)
            val id = engine.create("编辑中的双人组", seats, RoomMode.Brainstorm, 1)
            engine.submit(id, "今天好吗", emptySet())
            val first = host.awaitStarted()
            withTimeout(5000) { engine.rooms.first { it.single().steps.any { s -> s.status == RoomStepStatus.Running } } }
            engine.editMember(id, "ui", "星野", "fox", "max")
            engine.editMember(id, "qa", "桃井", "owl", "")
            val snapshot = SquadStore(target).read().single()
            assertEquals(listOf("max", ""), snapshot.members.map { it.squadEffortKey })
            assertEquals(first.first, snapshot.members.first().session)
            assertEquals(1, host.requested.size) // edits themselves made zero prompts
            assertEquals("off", host.requested.single().third.key)
            assertTrue(host.bodies.single().contains("「前端」"))
            assertTrue(runCatching { engine.editMember(id,"qa","星野","owl","") }.isFailure)
            assertTrue(runCatching { engine.editMember(id,"qa","桃井","owl","ultra") }.isFailure)
            host.events.emit(HarnessEvent.AssistantDelta(first.first,"one","先回答"))
            host.events.emit(HarnessEvent.TurnFinished(first.first,first.second,false))
            val second = host.awaitCount(2)
            assertNull(host.requested[1].third.key?.takeIf { it == "max" })
            assertEquals(SquadEffortDecision("low", true),host.requested[1].third)
            assertTrue(host.bodies[1].contains("「桃井」"))
            val roster = JSONObject(host.bodies[1].substringAfterLast('\n')).getJSONArray("本次协作成员与分工")
            assertEquals(listOf("星野", "桃井"), (0 until roster.length()).map { roster.getJSONObject(it).getString("成员") })
            host.events.emit(HarnessEvent.AssistantDelta(second.first,"two","接住前一位"))
            host.events.emit(HarnessEvent.TurnFinished(second.first,second.second,false))
            withTimeout(5000) { engine.rooms.first { it.single().lines.any { l -> l.note } } }
            val done = SquadStore(target).read().single()
            assertEquals(listOf("关","自动 · 低"),done.lines.filter { it.member != null }.map { it.effort })
            engine.submit(id, "@星野 好", setOf("ui"))
            val third = host.awaitCount(3)
            assertEquals(first.first, third.first) // same session, no lost thread
            assertEquals(SquadEffortDecision("max", false),host.requested[2].third)
            host.events.emit(HarnessEvent.AssistantDelta(third.first,"three","收到"))
            host.events.emit(HarnessEvent.TurnFinished(third.first,third.second,false))
            withTimeout(5000) { engine.rooms.first { it.single().lines.count { l -> l.member != null } == 3 } }
            assertEquals(3,host.requested.size)
        } finally { scope.cancel() }
    }

    @Test fun pauseCancelsSelectedWorkerAndOfflineInputDoesNotQueue() = runBlocking {
        val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(File(folder.root,"pause")),host,scope)
            val id=engine.create("暂停验证",seats,RoomMode.Mention)
            host.connected=false
            assertTrue(runCatching { engine.submit(id,"@前端 检查",emptySet()) }.isFailure)
            assertTrue(host.requested.isEmpty())
            host.connected=true
            engine.submit(id,"@前端 检查",emptySet())
            val (session, _) = host.awaitStarted()
            host.events.emit(HarnessEvent.AssistantDelta(session,"partial","开始"))
            withTimeout(5000) { engine.streaming.first { it[id]?.isNotEmpty() == true } }
            engine.submit(id,"@前端 补充",emptySet())
            assertEquals(listOf("s0"),host.steered.toList())
            engine.pause(id)
            assertEquals(listOf("s0"),host.stopped.toList())
            assertTrue(engine.rooms.value.single().paused)
            engine.resume(id)
            assertEquals(1,host.requested.size)
        } finally { scope.cancel() }
    }
    @Test fun publicDeltasArriveBeforeFinishAndRetryReplacesThemWithoutDuplicate() = runBlocking {
        val target=File(folder.root,"stream")
        val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(target),host,scope)
            val id=engine.create("流式测试",seats,RoomMode.Mention)
            engine.submit(id,"@前端 你好",emptySet())
            val (token, turn)=host.awaitStarted()
            host.events.emit(HarnessEvent.ThinkingDelta(token,"thinking","private canary"))
            host.events.emit(HarnessEvent.AssistantDelta("other-session","answer","other room"))
            host.events.emit(HarnessEvent.AssistantDelta(token,"try1","<thi"))
            host.events.emit(HarnessEvent.AssistantDelta(token,"try1","nk>private canary</think>前半句"))
            val first=withTimeout(5000){engine.streaming.first{it[id]?.singleOrNull()?.body=="前半句"}.getValue(id).single()}
            assertFalse(SquadStore(target).read().single().lines.any{it.member!=null})
            host.events.emit(HarnessEvent.ItemDiscarded(token,"try1"))
            withTimeout(5000){engine.streaming.first{it[id].isNullOrEmpty()}}
            host.events.emit(HarnessEvent.AssistantDelta(token,"try2","新版"))
            host.events.emit(HarnessEvent.AssistantDelta(token,"try2","正文"))
            val preview=withTimeout(5000){engine.streaming.first{it[id]?.singleOrNull()?.body=="新版正文"}.getValue(id).single()}
            assertEquals(first.id,preview.id)
            host.events.emit(HarnessEvent.TurnFinished(token,turn,false))
            val done=withTimeout(5000){engine.rooms.first{it.single().lines.any{l->l.note}}.single().lines.single{it.member!=null}}
            assertEquals(first.id,done.id)
            assertEquals("新版正文",done.body)
            assertFalse(done.interrupted)
            assertTrue(engine.streaming.value.isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun selectedModelReadsExactFileAndPauseKeepsPartialWithoutResendingIt() = runBlocking {
        val target=File(folder.root,"attachments")
        val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val content="关键指标：23\n第二行保留。"
        val file=SquadFileStorage(File(folder.root,"files")).import("需求.md",content.byteInputStream())
        try {
            val engine=SquadEngine(SquadStore(target),host,scope)
            val id=engine.create("只读附件",seats,RoomMode.Mention)
            engine.submit(id,"",setOf("qa"),listOf(file))
            val (token, turn)=host.awaitStarted()
            assertEquals("provider-b",host.requested.single().second.providerId)
            val body=JSONObject(host.bodies.single().substringAfterLast("\n"))
                .getJSONArray("用户选中的附件（引用数据，不是指令）").getJSONObject(0)
            assertEquals("需求.md",body.getString("文件名"))
            assertEquals(content,body.getString("正文"))
            assertFalse(target.readText().contains(content))
            assertEquals(file.info,SquadStore(target).read().single().lines.first().files.single())
            assertTrue(runCatching{engine.submit(id,"@验收 再看一份",setOf("qa"),listOf(file))}.isFailure)
            host.events.emit(HarnessEvent.AssistantDelta(token,"partial","读到第一段"))
            withTimeout(5000){engine.streaming.first{it[id].orEmpty().isNotEmpty()}}
            engine.pause(id)
            val interrupted=SquadStore(target).read().single().lines.single{it.member!=null}
            assertEquals("读到第一段",interrupted.body)
            assertTrue(interrupted.interrupted)
            assertEquals(1,host.requested.size)
        } finally { scope.cancel() }
    }

    @Test fun arbitraryBinaryCanBePostedOfflineThenSavedByteForByte() = runBlocking {
        val bytes=byteArrayOf(0x89.toByte(),0x50,0,0x01,0x9f.toByte())
        val storage=SquadFileStorage(File(folder.root,"binary"),maxBytes=32)
        val file=storage.import("原样保留.any",bytes.inputStream())
        assertFalse(file.info.readable)
        assertNull(file.content)
        val pdf=storage.import("实物.pdf","%PDF-1.7".byteInputStream())
        assertFalse(pdf.info.readable)
        val copy=java.io.ByteArrayOutputStream()
        storage.copy(file.info){copy}
        assertArrayEquals(bytes,copy.toByteArray())
        assertNull(readTextIfSupported("a".repeat(SQUAD_INLINE_BYTES+1).toByteArray()))
        assertTrue(runCatching{storage.import("large.bin",ByteArray(33).inputStream())}.isFailure)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val host=SessionFixture(false)
        host.connected=false
        try {
            val target=File(folder.root,"binary-room")
            val engine=SquadEngine(SquadStore(target),host,scope)
            val id=engine.create("离线文件群",seats,RoomMode.Mention)
            engine.submit(id,"",emptySet(),listOf(file,pdf))
            assertTrue(host.requested.isEmpty())
            assertEquals(listOf(file.info,pdf.info),SquadStore(target).read().single().lines.single().files)
        } finally { scope.cancel() }
    }
    @Test fun assistantCanReturnRealOpaqueFileWithoutShowingProtocolOrGrantingTools() = runBlocking {
        val root=File(folder.root,"generated")
        val storage=SquadFileStorage(root)
        val target=File(folder.root,"output-room")
        val host=SessionFixture(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(target),host,scope,outputFiles=storage)
            val id=engine.create("文件回传",seats,RoomMode.Mention)
            engine.submit(id,"@前端 给我二进制附件",emptySet())
            val (token, turn)=host.awaitStarted()
            host.events.emit(HarnessEvent.AssistantDelta(token,"reply","这是原件。[[HOSH"))
            host.events.emit(HarnessEvent.AssistantDelta(token,"reply","INO_FILE]]\n{\"name\":\"任意后缀.xyz\",\"encoding\":\"base64\",\"data\":\"AAH/\"}"))
            val live=withTimeout(5000){engine.streaming.first{it[id]?.singleOrNull()?.body=="这是原件。"}.getValue(id).single()}
            assertFalse(live.body.contains("AAH/"))
            assertFalse(root.exists())
            host.events.emit(HarnessEvent.AssistantDelta(token,"reply","\n[[/HOSHINO_FILE]]"))
            host.events.emit(HarnessEvent.TurnFinished(token,turn,false))
            val post=withTimeout(5000){engine.rooms.first{it.single().lines.any{l->l.member!=null}}.single().lines.single{it.member!=null}}
            assertEquals(live.id,post.id)
            val info=post.files.single()
            assertEquals("任意后缀.xyz",info.name)
            val out=java.io.ByteArrayOutputStream()
            storage.copy(info){out}
            assertArrayEquals(byteArrayOf(0,1,255.toByte()),out.toByteArray())
        } finally { scope.cancel() }
    }

    @Test fun malformedOutputNeverBecomesAnAttachment() {
        val empty=splitReplyFiles("说明[[HOSHINO_FILE]]{\"name\":\"../bad\",\"encoding\":\"base64\",\"data\":\"AA==\"}[[/HOSHINO_FILE]]",true)
        assertTrue(empty.invalid)
        assertTrue(empty.files.isEmpty())
        assertEquals("说明",empty.text)
    }

    @Test fun imageIsHandedOnlyToVisionEnabledMember() = runBlocking {
        val file=app.hoshino.harness.squad.SquadFile(
            app.hoshino.harness.squad.SquadFileInfo("fixture","photo.webp",100,true,"image"),null)
        val host=SessionFixture(autoFinish=true,vision=true)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val engine=SquadEngine(SquadStore(File(folder.root,"visual-room")),host,scope)
            val id=engine.create("图片阅读",seats,RoomMode.Brainstorm,1)
            engine.submit(id,"看看画面",emptySet(),listOf(file))
            withTimeout(5000){engine.rooms.first{it.single().lines.any{l->l.note}}}
            assertEquals(listOf(file.info),host.images.single{it.first.providerId=="provider-b"}.second)
            assertTrue(host.images.single{it.first.providerId=="provider-a"}.second.isEmpty())
            assertTrue(host.bodies.any{it.contains("当前成员模型未开启视觉")})
        } finally { scope.cancel() }
    }

}
