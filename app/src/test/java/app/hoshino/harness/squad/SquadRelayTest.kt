package app.hoshino.harness.squad

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class SquadRelayTest {
    private fun plan(voices:Int, passes:Int) = SquadPlan.from("test",
        (1..voices).map{ Seat("m$it","成员$it","独立职责") }, emptySet(), RoomMode.Brainstorm, passes)

    @Test fun boundedAcrossTwentyFourSchedulesNoRetriesAndOnlyCommittedEvidence() = runBlocking {
        for (voices in 2..5) for (passes in 1..2) for(failure in 0..2) {
            val p=plan(voices,passes)
            val slots=AtomicInteger()
            val peak=AtomicInteger()
            val started=ConcurrentHashMap.newKeySet<String>()
            val published=ConcurrentHashMap.newKeySet<String>()
            val skipped=mutableSetOf<String>()
            val expectedFails=when(failure) {
                1 -> setOf("m1")
                2 -> setOf("m2")
                else -> emptySet()
            }
            val accepted=withTimeout(2000) {
                p.discuss<String>(4,skip={r -> assertTrue(skipped.add(r.id))}) { r, known, missing ->
                    assertTrue(started.add(r.id))
                    assertTrue(known.keys.all(published::contains))
                    assertTrue(known.keys.intersect(missing).isEmpty())
                    val n=slots.incrementAndGet()
                    peak.updateAndGet { maxOf(it,n) }
                    try {
                        delay(if (r.seat.id=="m1") 8L else 1L)
                        if(r.seat.id in expectedFails) null
                        else r.id.also{published.add(it)}
                    } finally {slots.decrementAndGet()}
                }
            }
            assertEquals(p.rounds.filterNot{it.seat.id in expectedFails}.map{it.id}.toSet(),accepted)
            assertEquals(if (passes==2) expectedFails.size else 0,skipped.size)
            assertEquals(p.rounds.size-skipped.size,started.size)
            assertTrue(peak.get() in 1..2)
            assertEquals(0,slots.get())
        }
    }

    @Test fun pauseCancelsBothLanesAndNeverLaunchesQueuedMembers() = runBlocking {
        val arrived=Channel<Round>(10)
        var cancelled=0
        val job=launch {
            plan(5,2).discuss<String>(5,skip={fail("not a retry")}) {r,_,_ ->
                try { arrived.send(r);awaitCancellation() }
                finally { cancelled++ }
            }
        }
        withTimeout(2000){assertNotEquals(arrived.receive().id,arrived.receive().id)}
        job.cancelAndJoin()
        assertTrue(arrived.tryReceive().isFailure)
        assertEquals(2,cancelled)
    }
}
