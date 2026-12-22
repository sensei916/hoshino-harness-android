package app.hoshino.harness.phone

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class VisibleControlTest {
    private var now = 0L
    private val gate = ControlArbiter { now }
    private val task = ControlArbiter.Turn("local", 7)
    private val pkg = "example.fixture"
    private val a = UiElement("e1","Button","Start",listOf(20,20,110,110),52,52,clickable=true)
    private val b = a.copy(ref="e2",name="Details")
    private val screen = ScreenSnapshot("obs",pkg,500,800,listOf(a),123)
    private val tap = PhoneStep(StepKind.tap,target="Start",expect=Expectation(text="Details"))

    @Test fun cursorRedirectsAndPulseNeverLandsBetweenTargets() {
        val track = CursorTrack()
        val view = PreviewTransform(500,800,250,500)
        val aim = GuideScene(4,1,100,200,false)
        val origin = track.frame(aim,view,1f,0L,true)
        val mid = track.frame(aim,view,1f,20L,true)
        assertTrue(mid.moving && mid.x < origin.x)
        val other = GuideScene(4,1,300,400,true)
        assertEquals(mid.x,track.frame(other,view,1f,20L,true).x,0.01f)
        val send = GuideScene(4,1,300,400,false,true)
        val hit = track.frame(send,view,1f,21L,true)
        assertEquals(view.toView(300,400),hit.x to hit.y)
        assertNotNull(hit.pulse)
        assertFalse(track.frame(send,view,1f,141L,true).moving)
        assertFalse(track.frame(aim,view,1f,150L,false).moving)
    }

    @Test fun noMainScreenNoImplicitReopen() {
        assertNull(gate.open(task,3,1,pkg))
        gate.start(task)
        assertNull(gate.open(task,0,1,pkg))
        assertNull(gate.open(task,-1,1,pkg))
        val l = gate.open(task,3,1,pkg)!!
        gate.close()
        gate.start(task)
        assertNull(gate.open(task,3,1,pkg))
        assertFalse(gate.dispatch(l){ fail(); true })
    }

    @Test fun mismatchExpiryAndTurnReplacement() {
        gate.start(task)
        val service = Any()
        val helper = Any()
        val l = gate.open(task,3,1,pkg,8,service,helper)!!
        assertNull(gate.open(task,3,1,"other",8,service,helper))
        assertNull(gate.open(task.copy(session="other"),3,1,pkg,8,service,helper))
        assertNull(gate.open(task,3,2,pkg,8,service,helper))
        assertNull(gate.open(task,3,1,pkg,9,service,helper))
        assertNull(gate.open(task,3,1,pkg,8,Any(),helper))
        assertNull(gate.open(task,3,1,pkg,8,service,Any()))
        now = 60_000
        assertFalse(gate.valid(l))
        gate.start(task.copy(number=8))
        assertFalse(gate.dispatch(l){ fail(); true })
    }

    @Test fun countdownStartsOnPresentationAndCannotBeReplayed() = runBlocking {
        gate.start(task)
        val l = gate.open(task,3,1,pkg)!!
        val result = async(start=CoroutineStart.UNDISPATCHED) { gate.ask(l,"fixture",true) }
        val r = gate.review.value!!
        now = 10_000
        assertFalse(gate.answer(r,true))
        gate.displayed(r)
        now += 2999
        assertFalse(gate.answer(r,true))
        assertFalse(gate.dispatch(l){ fail();true })
        now++
        assertTrue(gate.answer(r,true))
        assertFalse(gate.answer(r,true))
        assertTrue(result.await())
        assertNull(gate.review.value)
    }

    @Test fun stopWakesPendingReview() = runBlocking {
        gate.start(task)
        val l = gate.open(task,3,1,pkg)!!
        val result = async(start=CoroutineStart.UNDISPATCHED) { gate.ask(l,"fixture",false) }
        val r = gate.review.value!!
        gate.close()
        assertFalse(result.await())
        assertFalse(gate.answer(r,true))
        assertFalse(gate.valid(l))
    }

    @Test fun oneInFlightDoesNotBlockStopAndCannotBeFollowed() {
        gate.start(task)
        val l = gate.open(task,3,1,pkg)!!
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val t = thread {
            gate.dispatch(l) {
                entered.countDown()
                done.await(3,TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            assertFalse(gate.dispatch(l){ fail(); true })
            gate.close()
            assertTrue(gate.busy())
            assertFalse(gate.valid(l))
        } finally { done.countDown(); t.join() }
        assertFalse(gate.busy())
        assertFalse(gate.dispatch(l){ fail(); true })
    }

    @Test fun rejectAmbiguousBlindCoordinatesAndChangingState() {
        assertEquals(a,PlanGuard.exact(tap,screen))
        assertNull(PlanGuard.exact(tap,screen.copy(elements=listOf(a,a.copy(ref="other")))))
        assertNull(PlanGuard.exact(tap.copy(target="Sta"),screen))
        assertNull(PlanGuard.exact(tap.copy(x=30,y=30),screen))
        assertNull(PlanGuard.exact(tap.copy(enter=true),screen))
        for (x in listOf(a.copy(ocr=true),a.copy(password=true),a.copy(enabled=false))) {
            assertNull(PlanGuard.exact(tap,screen.copy(elements=listOf(x))))
        }
        assertFalse(PlanGuard.same(screen,screen.copy(width=501)))
        assertFalse(PlanGuard.same(screen,screen.copy(hash=1)))
        assertFalse(PlanGuard.same(screen,screen.copy(elements=listOf(b))))
        assertFalse(PlanGuard.safe(screen.copy(secure=true),pkg))
        assertFalse(PlanGuard.safe(screen.copy(overlayPackages=listOf("other")),pkg))
        assertFalse(PlanGuard.safe(screen,"other"))
    }

    @Test fun exactBatchRequiresLinkedPostcondition() {
        val next = PhoneStep(StepKind.tap,target="Details")
        assertTrue(PlanGuard.legal(listOf(tap,next),pkg))
        assertFalse(PlanGuard.legal(listOf(tap.copy(expect=null),next),pkg))
        assertFalse(PlanGuard.legal(listOf(tap,next.copy(target="Skip")),pkg))
        assertFalse(PlanGuard.legal(listOf(tap,next.copy(kind=StepKind.back)),pkg))
        assertFalse(PlanGuard.legal(listOf(tap.copy(expect=Expectation(app="other"))),pkg))
    }

    @Test fun syntheticBridgePlanUsesFreshExactEvidence() = runBlocking {
        var clock = 0L
        var current = screen
        val refs = mutableListOf<String>()
        val port = object: PhonePort {
            override val exactExpect = true
            override fun now() = clock
            override suspend fun read() = current
            override suspend fun awaitChange(timeoutMs: Long): Boolean {
                clock += 10
                current = screen.copy(elements=listOf(b),hash=200)
                return true
            }
            override suspend fun waitQuiet(quietMs: Long,timeoutMs: Long): Boolean { clock += quietMs; return true }
            override suspend fun perform(step: PhoneStep,target: UiElement?): ActionOutcome {
                assertEquals(PlanGuard.exact(step,current),target)
                refs += target!!.ref
                current = screen.copy(elements=listOf(b.copy(name=if (refs.size==1) "Details pending" else "Done")),hash=201)
                return ActionOutcome(true)
            }
        }
        val steps = PhoneStep.parseAll(JSONArray("""[{"action":"tap","target":"Start","expect":{"text":"Details"}},
            {"action":"tap","target":"Details","expect":{"text":"Done"}}]"""))
        assertTrue(PlanGuard.legal(steps,pkg))
        val result = StepRunner(port,{ false }).run(steps)
        assertTrue(result.completed)
        assertEquals(listOf("e1","e2"),refs)
        assertEquals(10L,clock)
    }

    @Test fun traceContainsOnlyBoundedNumericEvents() {
        val trace = PhoneTrace { now++ }
        repeat(300) { trace.mark(PhoneTrace.Phase.START) }
        assertEquals(256,trace.snapshot().size)
        assertEquals(300L,trace.snapshot().last().batch)
    }

    @Test fun cropRequiresUniqueTargetAndStableGeometry() {
        val blank = VisualDelta.sample(500,800) { _,_ -> 0 }
        val change = VisualDelta.sample(500,800) { x,y -> if (x in 30..74 && y in 31..82) 1 else 0 }
        val rect = change.crop(blank,listOf(a))!!
        assertTrue(a.px in rect.x until rect.x+rect.w)
        assertTrue(a.py in rect.y until rect.y+rect.h)
        assertNull(change.crop(null,listOf(a)))
        assertNull(change.crop(blank,listOf(a,b)))
        assertNull(blank.crop(blank,listOf(a)))
        assertNull(change.crop(VisualDelta.sample(800,500){ _,_ -> 0 },listOf(a)))
        assertNull(VisualDelta.sample(500,800){ _,_ -> 1 }.crop(blank,listOf(a)))
    }
}
