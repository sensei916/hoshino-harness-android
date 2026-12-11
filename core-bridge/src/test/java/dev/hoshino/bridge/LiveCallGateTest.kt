package dev.hoshino.bridge

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LiveCallGateTest {
 private val key=LiveCallGate.Key("room-member",3,14,"provider-id","render_interactive_ui")
 @Test fun independentTransportsJoinOnlyExactDurableCall()=runTest {
   val gate=LiveCallGate();val waiting=async(start=CoroutineStart.UNDISPATCHED){gate.await(key)}
   gate.start("room-member",3)
   listOf(key.copy(turn=4),key.copy(seq=18),key.copy(session="other"),key.copy(tool="pin_interactive_ui")).forEach(gate::observed)
   assertFalse(waiting.isCompleted)
   gate.observed(key);assertTrue(waiting.await());assertEquals("stored",gate.claim(key){"stored"});assertNull(gate.claim(key){"again"})
 }
 @Test fun cancelledFinishedOrSupersededLeasesCannotBeUsedAndOldEndCannotEraseNew()=runTest{
   val g=LiveCallGate();g.start(key.session,3);g.observed(key);g.finished(key.session,3,key.call);assertNull(g.claim(key){true})
   g.start(key.session,4);val newer=key.copy(turn=4,seq=21);g.observed(newer);g.end(key.session,3)
   assertNull(g.claim(key){true});assertTrue(g.await(newer,20));g.forget(key.session);assertNull(g.claim(newer){true})
   assertFalse(g.await(newer,20));g.observed(newer);assertNull(g.claim(newer){true})
 }
 @Test fun noCrossSessionOrTransportReplay()=runTest{
   val g=LiveCallGate();g.start(key.session,3);g.observed(key);assertNull(g.claim(key.copy(session="direct")){true})
   g.reset();assertNull(g.claim(key){true});assertFalse(g.await(key,10))
 }
}
