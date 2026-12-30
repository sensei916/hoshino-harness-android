package app.hoshino.harness.phone

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real monotonic clock + production code, simulated app changes. This is never a physical-device result. */
class M4StepBenchmarkTest {
    private val tape = "SDRNAQIHAAJ7fQEAE3sidGFyZ2V0Ijoi5pCc57SiIn1y8bI2i0czqc8dC126gkHzsnnTFOTXNEYWpCnOtDQSSw=="

    private class Fixture : PhonePort {
        private var transition = 0L
        private var sequence = 0
        private val base = List(120) { i ->
            UiElement("e$i", if (i == 0) "panel" else "button", if (i == 40) "搜索" else "功能$i",
                listOf(10, i * 8, 890, i * 8 + 7), clickable = i > 0, level = if (i == 0) 0 else 1)
        }
        private var current = ScreenSnapshot("0", "org.example", 900, 1800, base)
        override fun now() = System.nanoTime() / 1_000_000
        override suspend fun read() = current
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome {
            check(step.kind == StepKind.tap && target?.ref == "e40")
            sequence++
            delay(8L + (sequence * 17 % 31))
            val updated = base.toMutableList()
            updated[40] = base[40].copy(selected = sequence % 2 == 1)
            current = ScreenSnapshot(sequence.toString(), "org.example", 900, 1800, updated)
            transition = now()
            return ActionOutcome(true)
        }
        override suspend fun awaitChange(timeoutMs: Long) = error("Unexpected wait for event")
        override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long) = error("Expected adaptive path")
        override suspend fun <T> watch(block: suspend (ChangeProbe) -> T): T {
            val before = current
            val hash = DeltaTreeEngine.digest(before).root
            return block(object : ChangeProbe {
                override fun events() = 1L + sequence % 11
                override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long) = false
                override suspend fun awaitStableChange() = awaitStableChange(2_500L)
                override suspend fun awaitStableChange(capMs: Long) = AdaptiveChangeWait.awaitStableChange(
                    { now() }, { delay(it) }, { null }, { now() - transition },
                    { hash != DeltaTreeEngine.digest(current).root }, null, capMs, { events() }, 700,
                    { AdaptiveChangeWait.busy(current) })
            })
        }
    }

    @Test fun nearestRankIncludesTheLongTail() {
        val sample = StepStats.summarize((1L..100L).toList().reversed())
        assertEquals(95L, sample.json().getLong("p95"))
        assertTrue(StepStats.summarize(emptyList()).json().isNull("p95"))
    }

    @Test fun measuredJvmNavigation() = runBlocking {
        assumeTrue(System.getenv("HOSHINO_VERIFY_ARM64_IMAGE") == "1")
        val port = Fixture()
        val runner = StepRunner(port, ApprovalGate { error("Unexpected approval") }, macro = true)
        val times = mutableListOf<Long>()
        repeat(105) { i ->
            val start = System.nanoTime()
            val action = MacroVm.decode(tape).last().copy(ref = "expired")
            val result = runner.run(listOf(action))
            assertNull(result.stoppedAt)
            val step = result.results.single()
            assertTrue(step.ok && step.change?.settled == true && step.change?.treeChanged == true)
            val diff = DeltaTreeEngine.diff(result.initialScreen, requireNotNull(result.screen))
            assertEquals(setOf("e0","e40"), diff.dirty.toSet())
            assertTrue(diff.json().getJSONArray("dirty").length() == 2)
            if (i >= 5) times += (System.nanoTime() - start) / 1_000_000
        }
        val data = StepStats.summarize(times).json()
        val pass = data.getLong("p50") <= 180 && data.getLong("p95") <= 276
        data.put("samplesMs", JSONArray(times)).put("pass", pass).put("warmup", 5)
            .put("scope", "JVM wall clock. Simulated 120-node app with 8–38 ms event delay. No Android input or Binder.")
        println("M4_STEP_JVM $data")
        assertTrue(pass)
    }
}
