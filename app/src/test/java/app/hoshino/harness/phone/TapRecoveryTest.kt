package app.hoshino.harness.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Deterministic Android-like port. Accepted input, click receipt and a changed screen are independent. */
class TapRecoveryTest {
    private val icon = el("e1", "Details", listOf(800, 400, 830, 420)).copy(longClickable = true)
    private val home = snap(icon).copy(hash = 1)
    private val page = snap(el("e2", "Results", listOf(0, 30, 100, 100))).copy(hash = 2)
    private val tap = PhoneStep(StepKind.tap, ref = "e1")

    private class Port(var screen: ScreenSnapshot, val first: TapRoute = TapRoute.Node) : PhonePort {
        val routes = mutableListOf<TapRoute>()
        var watches = 0
        var reads = 0
        var clock = 0L
        var received = false
        var changedFrame = false
        var stop: String? = null
        var eventCount = 0L
        var respond: (Port) -> Unit = {}
        var rejected = false
        var watchPoint: Pair<Int, Int>? = null
        override fun now() = clock
        override suspend fun read() = screen.also { reads++ }
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
            val route = step.retry ?: first
            routes += route
            clock += when (route) {
                TapRoute.Hold -> 650L
                TapRoute.Gesture -> 60L
                else -> 0L
            }
            return if (rejected) ActionOutcome(false, "not delivered") else ActionOutcome(true, tapRoute = route)
        }
        override suspend fun awaitChange(timeoutMs: Long): Boolean {
            clock += timeoutMs
            respond(this)
            return eventCount > 0
        }
        override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean {
            clock += minOf(quietMs, timeoutMs)
            return timeoutMs >= quietMs
        }
        override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T {
            watches++
            val baseline = screen
            return block(object : ChangeProbe {
                override fun events() = eventCount
                override fun clickAcknowledged() = received
                override fun visualChange() = changedFrame
                override fun trackTap(x: Int, y: Int) { watchPoint = x to y }
                override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long) = awaitChange(timeoutMs)
                override suspend fun awaitStableChange() = awaitStableChange(ChangeWait.CAP_MS)
                override suspend fun awaitStableChange(capMs: Long) = ChangeWait.awaitStableChange(
                    now = ::now,
                    sleep = { clock += it; respond(this@Port) },
                    frame = { null },
                    quietForMs = { clock },
                    treeChanged = { screen.hash != baseline.hash },
                    beforeFrame = null,
                    capMs = capMs,
                    eventsSinceAction = ::events,
                    noEventCapMs = StepRunner.noEventCap(baseline),
                )
            })
        }
    }

    private suspend fun Port.runTap(step: PhoneStep = tap) =
        StepRunner(this, { fail("unexpected approval"); false }, stopRequested = { stop }).run(listOf(step))

    @Test fun fastHitUsesTheOriginalWaitOneWatchAndTwoReads() = runBlocking {
        val port = Port(home)
        port.respond = { it.screen = page }
        val r = port.runTap()
        assertTrue(r.completed)
        assertEquals(home, r.initialScreen)
        assertEquals(page, r.screen)
        assertEquals(1, port.watches)
        assertEquals(2, port.reads)
        assertEquals(listOf(TapRoute.Node), port.routes)
        assertEquals(TapGeometry.center(icon, home.width, home.height), port.watchPoint)
        assertEquals(250L, port.clock)
        assertNull(r.results.single().detail)
    }

    @Test fun acceptedButSilentNodeGetsRealGestureOnTheSameStep() = runBlocking {
        val port = Port(home)
        port.respond = { if (it.routes.size == 2) it.screen = page }
        val r = port.runTap()
        assertTrue(r.completed)
        assertEquals(listOf(TapRoute.Node, TapRoute.Gesture), port.routes)
        assertEquals(1, port.watches)
        assertEquals(page, r.screen)
        val result = r.results.single()
        assertEquals("Node→Gesture", result.detail)
        assertTrue(result.change!!.changed)
        assertEquals(60L, result.timing!!.actMs)
        assertEquals(port.clock, result.timing.totalMs)
        assertEquals(port.clock, result.timing.waitMs + result.timing.actMs)
        assertEquals(result.timing.waitMs, result.change.waitedMs)
        assertEquals(860L, port.clock)
    }

    @Test fun silentCheckpointsAreExactWithAndWithoutANativeControl() = runBlocking {
        for (screen in listOf(home, snap())) {
            val p = Port(screen, TapRoute.Point)
            p.respond = { if (it.routes.size == 2) it.screen = page }
            val r = p.runTap(PhoneStep(StepKind.tap, x = 50, y = 40))
            assertTrue(r.completed)
            assertEquals((if (screen == home) 700L else 1200L) + 60L + 100L, p.clock)
        }
    }

    @Test fun thirdRouteRequiresTheSameLongClickableControl() = runBlocking {
        val port = Port(home)
        port.respond = { if (it.routes.last() == TapRoute.Hold) it.screen = page }
        val r = port.runTap()
        assertTrue(r.completed)
        assertEquals(listOf(TapRoute.Node, TapRoute.Gesture, TapRoute.Hold), port.routes)
        assertEquals(2210L, port.clock)
        val plain = Port(snap(icon.copy(longClickable = false)))
        val missed = plain.runTap()
        assertFalse(missed.completed)
        assertEquals(0, missed.stoppedAt)
        assertEquals(false, missed.results.single().change?.changed)
        assertTrue(missed.reason.orEmpty().contains("no_effect"))
        assertEquals(listOf(TapRoute.Node, TapRoute.Gesture), plain.routes)
        assertEquals(Effect.no_effect, ActionEffects.of(missed.initialScreen, missed.screen).effect)
    }

    @Test fun explicitLongPressCannotTurnIntoAShortClick() = runBlocking {
        val p = Port(home)
        p.respond = { if (it.routes.last() == TapRoute.Hold) it.screen = page }
        assertTrue(p.runTap(tap.copy(kind = StepKind.long_press)).completed)
        assertEquals(listOf(TapRoute.Node, TapRoute.Hold), p.routes)
    }

    @Test fun pointAndOcrMissUseOneAlternateGestureNeverAnImplicitHold() = runBlocking {
        for (s in listOf(snap(), home, snap(icon.copy(clickable = false, ocr = true)))) {
            val p = Port(s, TapRoute.Point)
            p.respond = { if (it.routes.last() == TapRoute.Gesture) it.screen = page }
            val r = p.runTap(PhoneStep(StepKind.tap, x = 815, y = 410))
            assertEquals(listOf(TapRoute.Point, TapRoute.Gesture), p.routes)
            assertTrue(r.completed)
            assertTrue(p.clock <= ChangeWait.CAP_MS)
        }
    }

    @Test fun delayedUiEventOrReceiptSuppressesDuplicateInput() = runBlocking {
        val p = Port(home)
        p.respond = {
            it.eventCount = 1
            if (it.clock >= 1500) it.screen = page
        }
        assertTrue(p.runTap().completed)
        assertEquals(listOf(TapRoute.Node), p.routes)
        val ack = Port(home)
        ack.respond = { it.eventCount = 1; it.received = true }
        val r = ack.runTap()
        assertTrue(r.completed)
        assertFalse(r.results.single().change!!.changed)
        assertTrue(r.results.single().detail.orEmpty().contains("received"))
        assertEquals(listOf(TapRoute.Node), ack.routes)
    }

    @Test fun unchangedTreeStillConfirmsKeyboardToggleWindowAndCrossAppChanges() = runBlocking {
        for (after in listOf(
            home.copy(keyboardShown = true),
            home.copy(elements = listOf(icon.copy(checked = true))),
            home.copy(elements = listOf(icon.copy(windowId = 22))),
            home.copy(overlayPackages = listOf("com.other")),
            home.copy(packageName = "com.other"),
        )) {
            val p = Port(home)
            p.respond = { it.screen = after }
            val result = p.runTap()
            assertTrue(result.completed)
            assertTrue(result.results.single().change!!.changed)
            assertEquals(1, p.routes.size)
            assertNull(result.pending)
            assertNull(result.needsUser)
        }
    }

    @Test fun colourOnlyChangeIsConfirmedButNoiseIsNot() = runBlocking {
        val a = IntArray(81) { 0xffff0000.toInt() }
        val b = a.clone()
        b[0] = 0xff008000.toInt()
        assertFalse(FrameMath.patchDiffers(a, b))
        repeat(8) { b[it] = b[0] }
        assertTrue(FrameMath.patchDiffers(a, b))
        val p = Port(home)
        p.respond = { it.changedFrame = true }
        val r = p.runTap()
        assertTrue(r.completed && r.frameChanged)
        assertFalse(r.results.single().change!!.treeChanged)
        assertEquals(1, p.routes.size)
    }

    @Test fun expectationIsRecheckedAfterRetryWithASharedDeadline() = runBlocking {
        val step = tap.copy(expect = Expectation(text = "Results", timeoutMs = 1500))
        val p = Port(home)
        p.respond = { if (it.routes.size == 2) it.screen = page }
        val r = p.runTap(step)
        assertTrue(r.completed)
        assertEquals(true, r.results.single().met)
        assertEquals(2, p.routes.size)
        assertTrue(p.clock <= 1500)
        val miss = Port(home)
        val timedOut = miss.runTap(step)
        assertFalse(timedOut.completed)
        assertEquals(false, timedOut.results.single().met)
        assertEquals(1500, miss.clock)
        assertEquals(2, miss.routes.size)
        val different = Port(home)
        different.respond = { it.screen = page.copy(packageName = "other", elements = emptyList()) }
        assertFalse(different.runTap(step).completed)
        assertEquals(1500, different.clock)
        assertEquals(1, different.routes.size)
    }

    @Test fun quietAloneIsNotAClickReceiptAndExplicitTimeoutDoesNotStartOver() = runBlocking {
        val quiet = tap.copy(expect = Expectation(quiet = true, timeoutMs = 1000))
        val port = Port(home)
        assertFalse(port.runTap(quiet).completed)
        assertEquals(listOf(TapRoute.Node, TapRoute.Gesture), port.routes)
        assertTrue(port.clock <= 1000)
        val limit = Port(home)
        val step = tap.copy(expect = Expectation(text = "Results", timeoutMs = 850))
        assertFalse(limit.runTap(step).completed)
        assertEquals(850L, limit.clock)
        assertEquals(listOf(TapRoute.Node), limit.routes)
    }

    @Test fun nextTargetCanStillWakeTheBatchOnTheFirstPoll() = runBlocking {
        val port = Port(home)
        port.respond = { it.screen = if (it.routes.size == 1) page else home }
        val next = PhoneStep(StepKind.tap, target = "Results")
        val r = StepRunner(port, { false }).run(listOf(tap, next))
        assertTrue(r.completed)
        assertEquals(100L, r.results.first().timing!!.totalMs)
        assertEquals(2, port.routes.size)
    }

    @Test fun aFinalMissStopsTheBatchAndReturnsTheFreshScreen() = runBlocking {
        val p = Port(home)
        p.respond = { it.screen = home.copy(snapshotId = "latest") }
        val r = StepRunner(p, { false }).run(listOf(tap, PhoneStep(StepKind.back)))
        assertEquals(0, r.stoppedAt)
        assertFalse(r.results.single().ok)
        assertEquals("latest", r.screen!!.snapshotId)
        assertEquals(listOf(TapRoute.Node, TapRoute.Gesture, TapRoute.Hold), p.routes)
        assertEquals(ChangeWait.CAP_MS, p.clock)
    }

    @Test fun failedDispatchAndStopOrTakeoverNeverReachAnotherTransport() = runBlocking {
        val denied = Port(home)
        denied.rejected = true
        assertEquals("not delivered", denied.runTap().reason)
        assertEquals(1, denied.routes.size)
        for (reason in listOf("stop", "user_takeover")) {
            val p = Port(home)
            p.respond = { it.stop = reason }
            assertEquals(reason, p.runTap().reason)
            assertEquals(1, p.routes.size)
        }
        val manual = ManualTakeover()
        val original = manual.generation
        assertTrue(manual.begin("session", "test"))
        manual.end("test")
        assertTrue(manual.aiMayAct && manual.generation != original)
    }

    @Test fun freeModeExecutesSensitiveInputOnceWithoutApprovalsOrReplay() = runBlocking {
        for (node in listOf(icon.copy(name = "发送"), icon.copy(name = "确认支付"), icon.copy(name = "删除"),
            icon.copy(editable = true), icon.copy(checked = false), icon.copy(password = true))) {
            val p = Port(snap(node))
            val r = StepRunner(p, { fail("approval"); false }, noApproval = NoApprovalBypass { _, _ -> }).run(listOf(tap))
            assertNull(r.pending)
            assertNull(r.needsUser)
            assertEquals(listOf(TapRoute.Node), p.routes)
        }
    }
}
