package app.hoshino.harness.phone

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class M4PhoneTest {
    private val fixture="SDRNAQIHAAJ7fQEAE3sidGFyZ2V0Ijoi5pCc57SiIn1y8bI2i0czqc8dC126gkHzsnnTFOTXNEYWpCnOtDQSSw=="
    private val button=UiElement("e1","button","搜索",listOf(200,100,800,200),clickable=true,level=1)
    private val parent=UiElement("e0","panel","",listOf(0,0,999,999))
    private val screen=ScreenSnapshot("first","org.example",900,1800,listOf(parent,button))
    @Test fun nodeBytecodeAndUniqueRepair(){
        val decoded=MacroVm.decode(fixture)
        assertEquals(listOf(StepKind.back,StepKind.tap),decoded.map { it.kind })
        assertEquals("搜索",decoded.last().target)
        val broken=Base64.getDecoder().decode(fixture).apply { this[7]=1 }
        assertTrue(runCatching { MacroVm.decode(Base64.getEncoder().encodeToString(broken)) }.isFailure)
        val stale=decoded.last().copy(ref="old")
        assertEquals("e1",MacroVm.repair(stale,screen).ref)
        assertEquals("old",MacroVm.repair(stale,screen.copy(elements=listOf(button,button.copy(ref="e2")))).ref)
        assertEquals("old",MacroVm.repair(stale,screen.copy(secure=true)).ref)
    }
    @Test fun levelAwareDeltaAndProtectedFrames(){
        val next=screen.copy(elements=listOf(parent,button.copy(selected=true)))
        val d=DeltaTreeEngine.diff(screen,next)
        assertEquals(setOf("e0","e1"),d.dirty.toSet())
        assertTrue(DeltaTreeEngine.diff(next,next).dirty.isEmpty())
        assertEquals(listOf("e1"),DeltaTreeEngine.diff(next,next.copy(elements=listOf(parent))).gone)
        val secure=DeltaTreeEngine.diff(screen,screen.copy(secure=true))
        assertTrue(secure.dirty.isEmpty()&&secure.gone.isEmpty()&&secure.before==null)
        assertEquals("a430d84680aabd0b",DeltaTreeEngine.hash("hello").toULong().toString(16))
    }
    @Test fun adaptiveSignalTimingOnVirtualClock()=runBlocking {
        suspend fun time(change:Long,loading:Long=0L,count:Long=1L):ChangeWait.Result {
            var time=0L
            return AdaptiveChangeWait.awaitStableChange({time},{time+=it},{null},{(time-12).coerceAtLeast(0)},
                {time>=change},null,2500,{count},700,{time<loading})
        }
        val samples=(0 until 300).map { time(20L+it%44,count=(it%14+1).toLong()).waitedMs }.sorted()
        assertTrue(samples[284]<=120)
        println("AdaptiveChangeWait simulated event timeline, 300 samples, P50="+samples[149]+", P95="+samples[284]+" ms, virtual clock")
        assertTrue(time(42,512).waitedMs>=512)
        assertFalse(time(Long.MAX_VALUE,count=0).changed)
        assertTrue(time(1230).changed)
    }
    @Test fun streamedAnnotationsAreEphemeralAndSessionScoped(){
        val stream=LiveScreenStream()
        stream.start("a")
        stream.annotate("a",JSONArray(listOf(0,999,800,900)))
        assertEquals(1,stream.strokes.value.size)
        assertTrue(runCatching { stream.annotate("b",JSONArray(listOf(1,2,3,4))) }.isFailure)
        assertTrue(runCatching { stream.annotate("a",JSONArray(listOf(-10,0,999,0))) }.isFailure)
        stream.clear()
        assertTrue(stream.strokes.value.isEmpty())
        assertFalse(stream.active)
    }
}
