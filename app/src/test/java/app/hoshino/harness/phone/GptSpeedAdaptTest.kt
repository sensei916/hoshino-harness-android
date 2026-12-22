package app.hoshino.harness.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 287 GPT speed adaptation unit tests (Android side: VisualDelta dedup, GPT vision tiling, StepRunner fast paths). */
class GptSpeedAdaptTest {
    private val homeScreen = snap(
        el("e1", "微信", listOf(0, 0, 999, 80), clickable = false),
        el("e2", "搜索", listOf(800, 10, 960, 80)),
    ).copy(packageName = "com.tencent.mm", hash = 10)

    private val searchScreen = snap(
        el("e3", "搜索框", listOf(40, 10, 820, 80), clickable = true, editable = true, focused = true),
        el("e4", "取消", listOf(840, 10, 980, 80)),
    ).copy(packageName = "com.tencent.mm", hash = 20)

    private val resultScreen = snap(
        el("e3", "张三", listOf(40, 10, 820, 80), clickable = true, editable = true, focused = true),
        el("e5", "联系人张三", listOf(40, 140, 960, 240)),
    ).copy(packageName = "com.tencent.mm", hash = 30)

    @Test fun visualDeltaSameAsDetectsIdenticalAndChangedFrames() {
        val a = VisualDelta.sample(540, 1200) { x, y -> (x * 3 + y * 7) and 0xFFFFFF }
        val b = VisualDelta.sample(540, 1200) { x, y -> (x * 3 + y * 7) and 0xFFFFFF }
        val changed = VisualDelta.sample(540, 1200) { x, y -> if (x in 100..200 && y in 200..300) 0 else (x * 3 + y * 7) and 0xFFFFFF }
        val resized = VisualDelta.sample(1200, 540) { x, y -> (x * 3 + y * 7) and 0xFFFFFF }
        assertTrue(a.sameAs(b))
        assertFalse(a.sameAs(null))
        assertFalse(a.sameAs(changed))
        assertFalse(a.sameAs(resized))
    }

    @Test fun shotScaleAlignsWithGptVisionTiles() {
        // 1080x2400 -> 461x1024 = 2 tiles (425 tokens) vs 576x1280 = 6 tiles (1105 tokens, -61.5%).
        val (w20, h20) = ShotScale.target(1080, 2400)
        assertEquals(461 to 1024, w20 to h20)
        assertEquals(2, ShotScale.gptVisionTiles(w20, h20))
        assertEquals(6, ShotScale.gptVisionTiles(576, 1280))
        // 1080x1920 -> 576x1024 = 4 tiles (765 tokens) vs 720x1280 = 6 tiles (1105 tokens, -30.8%).
        val (w16, h16) = ShotScale.target(1080, 1920)
        assertEquals(576 to 1024, w16 to h16)
        assertEquals(4, ShotScale.gptVisionTiles(w16, h16))
        assertEquals(6, ShotScale.gptVisionTiles(720, 1280))
    }

    @Test fun shotScaleGradesAuxResolutionForAllModelFamiliesWhenRichTreePresent() {
        // 288: rich-tree auxiliary screenshots scale to MAX_LONG_AUX=768 (1080x2400 -> 346x768) while sparse/OCR keep 1024.
        assertEquals(461 to 1024, ShotScale.targetFor(1080, 2400, richTree = false))
        val (aw, ah) = ShotScale.targetFor(1080, 2400, richTree = true)
        assertEquals(346 to 768, aw to ah)
        // Claude: (461*1024)/750 = 630 tokens -> (346*768)/750 = 355 tokens (-43.7%).
        assertEquals(630, ShotScale.claudeVisionTokens(461, 1024))
        assertEquals(355, ShotScale.claudeVisionTokens(aw, ah))
        // Gemini 768x768 tiles: 2 tiles (516 tokens) -> 1 tile (258 tokens, -50.0%).
        assertEquals(2, ShotScale.geminiVisionTiles(461, 1024))
        assertEquals(1, ShotScale.geminiVisionTiles(aw, ah))
        // Qwen-VL / GLM-V 28x28 patches: 17*37=629 -> 13*28=364 (-42.1%).
        assertEquals(629, ShotScale.qwenVisionPatches(461, 1024))
        assertEquals(364, ShotScale.qwenVisionPatches(aw, ah))
    }

    @Test fun openAppSkipsPreLaunchReadAndDoubleChangeWaitInFreeMode() = runBlocking {
        var reads = 0
        var clock = 0L
        var changeWaitCalled = false
        val port = object : PhonePort {
            override suspend fun read(): ScreenSnapshot { reads++; return homeScreen }
            override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
                clock += 180L
                return ActionOutcome(true, "opened com.tencent.mm on the agent display in 180ms (clickable)", openedInMs = 180L)
            }
            override suspend fun awaitChange(timeoutMs: Long): Boolean { clock += timeoutMs; return false }
            override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean { clock += quietMs; return true }
            override fun now(): Long = clock
            override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T = block(object : ChangeProbe {
                override suspend fun awaitStableChange(): ChangeWait.Result {
                    changeWaitCalled = true
                    clock += ChangeWait.QUIET_MS + ChangeWait.POLL_MS
                    return ChangeWait.Result(changed = true, treeChanged = true, frameChanged = false, settled = true, waitedMs = ChangeWait.QUIET_MS + ChangeWait.POLL_MS)
                }
                override fun events(): Long = 1L
                override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean { clock += timeoutMs; return false }
            })
        }
        val r = StepRunner(port, ApprovalGate { false }).run(listOf(PhoneStep(StepKind.open_app, app = "微信")))
        assertTrue(r.completed)
        assertEquals("only post-launch read should run (skipping blank-display pre-launch read)", 1, reads)
        assertFalse("open_app already ran LaunchReady; must skip redundant ChangeWait", changeWaitCalled)
        assertEquals(180L, clock)
        assertEquals(0L, r.results.single().timing!!.waitMs)
    }

    @Test fun batchNextStepPreconditionExitsEarlyWithoutFullQuietWindow() = runBlocking {
        var clock = 0L
        var cur = homeScreen
        var nextAt = Long.MAX_VALUE
        var nextSnap: ScreenSnapshot? = null
        val performed = mutableListOf<String>()

        fun sync(): ScreenSnapshot {
            if (clock >= nextAt) { nextSnap?.let { cur = it }; nextSnap = null; nextAt = Long.MAX_VALUE }
            return cur
        }

        val port = object : PhonePort {
            override suspend fun read(): ScreenSnapshot = sync()
            override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
                performed += step.kind.name
                when (step.kind) {
                    StepKind.tap -> if (step.ref == "e2") { nextSnap = searchScreen; nextAt = clock + 45L }
                    StepKind.type -> { nextSnap = resultScreen; nextAt = clock + 30L }
                    else -> Unit
                }
                return ActionOutcome(true)
            }
            override suspend fun awaitChange(timeoutMs: Long): Boolean {
                val until = clock + timeoutMs
                if (nextAt in clock..until) { clock = nextAt; return true }
                clock = until
                return false
            }
            override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean { clock += quietMs; return true }
            override fun now(): Long = clock
            override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T {
                val beforeHash = sync().hash
                return block(object : ChangeProbe {
                    override suspend fun awaitStableChange(): ChangeWait.Result {
                        // Standard ChangeWait would sleep at least 250 ms quiet window.
                        clock += ChangeWait.QUIET_MS + 50L
                        sync()
                        return ChangeWait.Result(changed = sync().hash != beforeHash, treeChanged = true, frameChanged = false, settled = true, waitedMs = ChangeWait.QUIET_MS + 50L)
                    }
                    override fun events(): Long = if (clock >= nextAt) 1L else 0L
                    override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean = awaitChange(timeoutMs)
                })
            }
        }

        val batch = listOf(
            PhoneStep(StepKind.tap, ref = "e2"),                // next step is type into newly focused field -> wakes at 45ms!
            PhoneStep(StepKind.type, text = "张三"),            // next step targets "联系人张三" -> wakes at 30ms!
            PhoneStep(StepKind.tap, target = "联系人张三"),      // last step -> normal ChangeWait (300ms)
        )
        val r = StepRunner(port, ApprovalGate { false }).run(batch)
        assertTrue(r.completed)
        assertEquals(listOf("tap", "type", "tap"), performed)
        assertEquals(45L, r.results[0].timing!!.waitMs)
        assertEquals(30L, r.results[1].timing!!.waitMs)
        // Two inter-step settles took 45 + 30 = 75ms instead of 2 x 300 = 600ms (saved 525ms on a 3-step batch!).
        assertTrue("expected early-return savings, total clock=$clock", clock <= 400L)
    }

    @Test fun openAppFollowedByTapWaitsBrieflyWhenNextTargetRendersLate() = runBlocking {
        var clock = 0L
        val skeleton = snap(
            el("e1", "微信", listOf(0, 0, 999, 80), clickable = false),
            el("e9", "底栏", listOf(0, 900, 999, 999)),
        ).copy(packageName = "com.tencent.mm", hash = 5)
        var readyAt = Long.MAX_VALUE
        var tappedRef: String? = null

        val port = object : PhonePort {
            override suspend fun read(): ScreenSnapshot = if (clock >= readyAt) homeScreen else skeleton
            override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
                return when (step.kind) {
                    StepKind.open_app -> {
                        clock += 150L
                        readyAt = clock + 80L // "搜索" appears 80ms after LaunchReady returns
                        ActionOutcome(true, "opened com.tencent.mm in 150ms (clickable)", openedInMs = 150L)
                    }
                    StepKind.tap -> {
                        tappedRef = target?.ref
                        ActionOutcome(true)
                    }
                    else -> ActionOutcome(true)
                }
            }
            override suspend fun awaitChange(timeoutMs: Long): Boolean {
                val until = clock + timeoutMs
                if (readyAt in clock..until) { clock = readyAt; return true }
                clock = until
                return false
            }
            override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean { clock += quietMs; return true }
            override fun now(): Long = clock
            override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T = block(object : ChangeProbe {
                override suspend fun awaitStableChange(): ChangeWait.Result {
                    clock += ChangeWait.QUIET_MS + 50L
                    return ChangeWait.Result(changed = true, treeChanged = true, frameChanged = false, settled = true, waitedMs = ChangeWait.QUIET_MS + 50L)
                }
                override fun events(): Long = if (clock >= readyAt) 1L else 0L
                override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean = awaitChange(timeoutMs)
            })
        }

        val r = StepRunner(port, ApprovalGate { false }).run(listOf(
            PhoneStep(StepKind.open_app, app = "微信"),
            PhoneStep(StepKind.tap, target = "搜索"),
        ))
        assertTrue("expected batch [open_app, tap] to wait for late target instead of failing", r.completed)
        assertEquals("e2", tappedRef)
        assertEquals(80L, r.results[0].timing!!.waitMs)
    }
}
