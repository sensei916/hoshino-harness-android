package app.hoshino.harness.squad

import android.app.Application
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SquadSessionDirectory
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[36])
class SquadRoomRemovalTest {
    @get:Rule val folder=TemporaryFolder()
    private val members=listOf("one" to "甲","two" to "乙").map{ (id,name)->
        RoomMember(Seat(id,name,"lead"),ModelRef("mock","m"),ReasoningEffort.Off)
    }
    private class Transport(var failPurge:Boolean=false):SquadTransport {
        override val connected=true
        override val events=MutableSharedFlow<HarnessEvent>(extraBufferCapacity=8)
        val sent=CompletableDeferred<String>()
        val retired=CopyOnWriteArrayList<Triple<String,Set<String>,Set<String>>>()
        val stopped=CopyOnWriteArrayList<String>()
        private val prefs=ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("squad-removal-"+UUID.randomUUID(),0)
        val directory=SquadSessionDirectory(prefs,false)
        val cleaned=CopyOnWriteArrayList<Set<String>>()
        var opened=0
        override fun available(model:ModelRef)=true
        override suspend fun openForRoom(roomId:String,title:String)="member${++opened}".also { directory.claim(roomId,it) }
        override suspend fun send(id:String,body:String,model:ModelRef,effort:SquadEffortDecision) {
            events.emit(HarnessEvent.TurnStarted(id,"t"));sent.complete(id)
        }
        override suspend fun retireRoom(roomId:String,candidates:Set<String>,protected:Set<String>){
            if(failPurge)error("simulated busy disk")
            cleaned.add(directory.forRemoval(roomId,candidates,protected))
            retired.add(Triple(roomId,candidates,protected))
        }
        override suspend fun steer(id:String,body:String){}
        override suspend fun stop(id:String){stopped+=id}
        override fun safeError(t:Throwable)="test"
    }
    @Test fun cannotDeleteDuringLiveTurnThenPausedDeleteDoesNotResurrectOnLateTextOrReopen()=runBlocking {
        val file=File(folder.root,"rooms");val original=File(folder.root,"original.txt").apply{writeText("keep")}
        val scope=CoroutineScope(Dispatchers.Default+SupervisorJob());val transport=Transport()
        try{
            val engine=SquadEngine(SquadStore(file),transport,scope)
            val doomed=engine.create("同名",members,RoomMode.Mention)
            val keep=engine.create("同名",members,RoomMode.Mention)
            engine.rename(keep,"只改了我")
            engine.submit(doomed,"@甲 一句",setOf("one"))
            val who=withTimeout(5000){transport.sent.await()}
            transport.events.emit(HarnessEvent.AssistantDelta(who,"chunk","第一句"))
            withTimeout(5000){engine.streaming.first{it[doomed]?.isNotEmpty()==true}}
            assertTrue(runCatching{engine.delete(doomed)}.isFailure);assertTrue(transport.retired.isEmpty())
            engine.pause(doomed);engine.delete(doomed)
            transport.events.emit(HarnessEvent.AssistantDelta(who,"late","迟到的数据"))
            transport.events.emit(HarnessEvent.TurnFinished(who,"t",false))
            assertNull(engine.streaming.value[doomed]);assertTrue(transport.stopped.contains(who))
            val survived=SquadStore(file).read().single()
            assertEquals(keep,survived.id);assertEquals("只改了我",survived.title)
            assertTrue(survived.lines.isEmpty());assertEquals("keep",original.readText())
            assertEquals(doomed,transport.retired.single().first)
            // Pause deliberately retires the transport lease; exact ownership was committed
            // before session creation, so that same log still retires with its room.
            assertEquals(setOf(who),transport.cleaned.single())
            assertTrue(runCatching{engine.submit(doomed,"再来",emptySet())}.isFailure)
        }finally{scope.cancel()}
    }
    @Test fun durableDeletionUnblocksEvenWhenPurgeFailsAndReopenRetriesOnlyOwnedSessions()=runBlocking {
        val file=File(folder.root,"rooms")
        val store=SquadStore(file)
        val old=SquadRoom("r-old","不应出现",members.mapIndexed{i,m->m.copy(session=if(i==0)"old-private" else "shared")},RoomMode.Mention)
        val keep=SquadRoom("r-other","旧群的同名成员",members.mapIndexed{i,m->m.copy(session=if(i==0)"keep-private" else "shared")},RoomMode.Mention)
        store.write(listOf(old,keep))
        val scope=CoroutineScope(Dispatchers.Default+SupervisorJob())
        try{
            val eng=SquadEngine(SquadStore(file),Transport(failPurge=true),scope)
            eng.delete(old.id)
            val reopen=SquadStore(file);assertEquals(listOf(keep.id),reopen.read().map{it.id})
            assertEquals(setOf(old.id),reopen.retired().keys)
            val transport=Transport()
            // Snapshot migration on cold boot includes both queued deletion owners and survivors.
            transport.directory.hydrate(reopen.retired()+mapOf(keep.id to keep.members.mapNotNullTo(hashSetOf()){it.session}))
            val restarted=SquadEngine(reopen,transport,scope)
            assertEquals(listOf(keep.id),restarted.rooms.value.map{it.id})
            withTimeout(5000){
                while(transport.retired.isEmpty() || SquadStore(file).let { it.read();it.retired().isNotEmpty() })delay(10)
            }
            val receipt=transport.retired.single()
            assertEquals(old.id,receipt.first)
            assertEquals(setOf("old-private"),receipt.second-receipt.third)
            assertTrue("keep-private" in receipt.third)
            assertEquals(setOf("old-private"),transport.cleaned.single())
        }finally{scope.cancel()}
    }
}
