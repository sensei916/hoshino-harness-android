package dev.hoshino.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KernelStartupTest {
    @Test fun firstLaunchOfNewVersionStartsAccelerated() {
        val chosen = FastStartPolicy.choose(FastStartState(KernelStartLevel.Legacy, 1, versionCode = 230), 231)
        assertEquals(KernelStartLevel.Fast, chosen.level); assertEquals(0, chosen.failures); assertEquals(231L, chosen.versionCode)
    }
    @Test fun sameVersionKeepsLevel() {
        val s = FastStartState(KernelStartLevel.NoSeccomp, 1, 231)
        assertEquals(s, FastStartPolicy.choose(s, 231))
    }
    @Test fun disabledAccelerationUsesLegacyArguments() {
        assertEquals(KernelStartLevel.Legacy, FastStartPolicy.choose(FastStartState(enabled = false, versionCode = 231), 231).level)
    }
    @Test fun twoEarlyFailuresStepDownOneLevelAtATime() {
        var s = FastStartState(versionCode = 231)
        s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.Fast); assertEquals(KernelStartLevel.Fast, s.level); assertEquals(1, s.failures)
        s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.Fast); assertEquals(KernelStartLevel.NoSeccomp, s.level); assertEquals(0, s.failures)
        s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.NoSeccomp); s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.NoSeccomp)
        assertEquals(KernelStartLevel.Legacy, s.level)
        s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.Legacy); s = FastStartPolicy.onEarlyFailure(s, KernelStartLevel.Legacy)
        assertEquals("legacy is the floor", KernelStartLevel.Legacy, s.level)
    }
    @Test fun readyClearsFailuresAndStaleFailureFromOtherLevelIsIgnored() {
        val s = FastStartState(KernelStartLevel.Fast, 1, 231)
        assertEquals(0, FastStartPolicy.onReady(s).failures)
        assertEquals(s, FastStartPolicy.onEarlyFailure(s, KernelStartLevel.NoSeccomp))
        assertEquals(KernelStartLevel.Fast, FastStartPolicy.reset(FastStartState(KernelStartLevel.Legacy, 1, 231, enabled = false)).level)
    }
    @Test fun onlyFastLevelDropsProotNoSeccomp() {
        assertTrue(KernelLaunchPlan.prootEnvironment(KernelStartLevel.Fast).isEmpty())
        assertEquals("1", KernelLaunchPlan.prootEnvironment(KernelStartLevel.NoSeccomp)["PROOT_NO_SECCOMP"])
        assertEquals("1", KernelLaunchPlan.prootEnvironment(KernelStartLevel.Legacy)["PROOT_NO_SECCOMP"])
    }
    @Test fun legacyLevelAddsNoNodeFlagsOrEnvironment() {
        assertTrue(KernelLaunchPlan.guestEnvironment(KernelStartLevel.Legacy).isEmpty())
        assertTrue(KernelLaunchPlan.nodeArguments(KernelStartLevel.Legacy, true).isEmpty())
        assertEquals(listOf("--import", KernelLaunchPlan.GUEST_PRELOAD), KernelLaunchPlan.nodeArguments(KernelStartLevel.Fast, true))
        assertTrue("no preload file, no --import", KernelLaunchPlan.nodeArguments(KernelStartLevel.Fast, false).isEmpty())
        assertEquals(listOf("NODE_COMPILE_CACHE=/root/.hoshino/cache/node-compile"), KernelLaunchPlan.guestEnvironment(KernelStartLevel.NoSeccomp))
    }
    @Test fun compileCacheIsKeyedByVersionAbiAndKernel() {
        val key = KernelLaunchPlan.compileCacheKey(253, "arm64-v8a", "fbb0f8850147e5f55b4ab205595e4842")
        assertEquals("v253-arm64-v8a-fbb0f8850147e5f5", key)
        assertEquals(listOf("NODE_COMPILE_CACHE=/root/.hoshino/cache/node-compile/$key"), KernelLaunchPlan.guestEnvironment(KernelStartLevel.Fast, key))
        assertTrue(key != KernelLaunchPlan.compileCacheKey(254, "arm64-v8a", "fbb0f8850147e5f55b4ab205595e4842"))
        assertTrue(key != KernelLaunchPlan.compileCacheKey(253, "x86_64", "fbb0f8850147e5f55b4ab205595e4842"))
        assertTrue(key != KernelLaunchPlan.compileCacheKey(253, "arm64-v8a", "0000f8850147e5f55b4ab205595e4842"))
        assertEquals("v1-abi-none", KernelLaunchPlan.compileCacheKey(1, "../", "/"))
    }
    @Test fun preloadFlushesCacheAndNeverThrows() {
        val src = KernelLaunchPlan.PRELOAD_SOURCE
        assertTrue(src.contains("flushCompileCache")); assertTrue(src.contains("try {")); assertTrue(src.contains("/root/.hoshino/runtime/node-boot.json"))
        assertTrue(src.contains(".unref()"))
        assertFalse("no Kotlin template left behind", src.contains("\$GUEST"))
    }
    @Test fun timelineSegmentsFollowStageOrder() {
        val t = StartupTimeline(1000, KernelStartLevel.Fast)
        t.mark("rootfs", 1010); t.mark("cleanup", 1015); t.mark("spawned", 1100); t.mark("ready", 4100)
        t.mark("node", 1400); t.mark("preload", 1500); t.mark("connected", 4200); t.mark("connected", 9999)
        val seg = t.segments().toMap()
        assertEquals(10L, seg["rootfs"]); assertEquals(300L, seg["node"]); assertEquals(100L, seg["preload"]); assertEquals(2600L, seg["ready"]); assertEquals(100L, seg["connected"])
        assertEquals(3200L, t.totalTo("connected")); assertNull(t.totalTo("synced"))
        t.outcome = "ready"
        assertTrue(t.summary(), t.summary().startsWith("内核冷启动 3.2s（加速）"))
        assertEquals(3200L, t.json().getLong("toConnectedMs"))
    }
    @Test fun reportKeepsLastTenStarts() {
        val dir = Files.createTempDirectory("startup").toFile()
        repeat(12) { i -> val t = StartupTimeline(1000L * i, KernelStartLevel.NoSeccomp); t.mark("connected", 1000L * i + 500); t.outcome = "ready"; StartupReport.write(dir, t) }
        val report = StartupReport.read(dir)!!
        assertEquals(10, report.getJSONArray("history").length())
        assertEquals(500L, report.getJSONObject("last").getLong("toConnectedMs"))
        assertTrue(report.getString("summary").contains("兼容"))
        assertNull(StartupReport.nodeBoot(dir))
        File(dir, "node-boot.json").writeText("""{"nodeStartedAt":5,"preloadAt":7,"compileCache":"on"}""")
        assertEquals("on", StartupReport.nodeBoot(dir)!!.getString("compileCache"))
    }
    @Test fun waitForPidExitPollsInsteadOfSleeping() {
        val proc = Files.createTempDirectory("proc").toFile()
        assertTrue(waitForPidExit(4242, 50, proc))
        File(proc, "4242").mkdirs()
        val start = System.nanoTime(); assertFalse(waitForPidExit(4242, 60, proc)); assertTrue((System.nanoTime() - start) / 1_000_000 >= 60)
    }
    @Test fun formatMsIsCompact() { assertEquals("850ms", formatMs(850)); assertEquals("2.4s", formatMs(2400)) }
}
