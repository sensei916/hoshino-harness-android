package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.ReasoningMap
import app.hoshino.harness.core.ReasoningPrefs
import app.hoshino.harness.core.SubagentFloor
import app.hoshino.harness.core.TaskStatus
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.UltraProgress
import app.hoshino.harness.core.UltraSettings
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** m2.32：推理等级滑块的档位映射 / 刻度吸附、Ultra 设置持久化、子代理进度 → 步骤组。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = app.hoshino.harness.preview.PreviewApplication::class, sdk = [36])
class ReasoningSliderTest {

    @Test fun sevenStopsInOrderWithUltraLast() {
        assertEquals(listOf("关", "低", "中", "高", "超高", "Max", "Ultra"), ReasoningMap.stops.map { it.label })
        assertEquals(listOf("off", "low", "medium", "high", "xhigh", "max", "ultra"), ReasoningMap.stops.map { it.key })
        assertFalse("Ultra 不是模型默认档", ReasoningEffort.Ultra in ReasoningEffort.modelDefaults)
        assertEquals(ReasoningEffort.XHigh, ReasoningEffort.parse("超高"))
        assertEquals(ReasoningEffort.Ultra, ReasoningEffort.parse("ULTRA"))
        assertEquals(ReasoningEffort.Max, ReasoningEffort.parse("Max"))
    }

    @Test fun wireEffortPerModel() {
        // 原生推理 + 未声明档位：按档名发；Ultra = max
        assertEquals("max", ReasoningMap.wireEffort(ReasoningEffort.Ultra, true))
        assertEquals("xhigh", ReasoningMap.wireEffort(ReasoningEffort.XHigh, true))
        assertNull(ReasoningMap.wireEffort(ReasoningEffort.Off, true))
        // GPT-5（minimal/low/medium/high）：Max / Ultra → high
        val gpt5 = listOf("minimal", "low", "medium", "high")
        assertEquals("high", ReasoningMap.wireEffort(ReasoningEffort.Max, true, gpt5))
        assertEquals("high", ReasoningMap.wireEffort(ReasoningEffort.Ultra, true, gpt5))
        // ChatGPT codex（low…xhigh）：Ultra → xhigh；Opus 4.6（无 xhigh）：超高 → high
        assertEquals("xhigh", ReasoningMap.wireEffort(ReasoningEffort.Ultra, true, listOf("low", "medium", "high", "xhigh")))
        assertEquals("high", ReasoningMap.wireEffort(ReasoningEffort.XHigh, true, listOf("low", "medium", "high", "max")))
        // 不支持推理参数：任何档都不发参数（内核用深度思考提示词）
        for (e in ReasoningEffort.entries) assertNull(ReasoningMap.wireEffort(e, false, gpt5))
        assertTrue(ReasoningMap.effect(ReasoningEffort.High, false, ProviderProtocol.OpenAICompatible).contains("深度思考"))
        assertTrue(ReasoningMap.effect(ReasoningEffort.Ultra, true, ProviderProtocol.OpenAICompatible).contains("子代理"))
        assertTrue(ReasoningMap.effect(ReasoningEffort.Max, true, ProviderProtocol.Anthropic).contains("effort=max"))
    }

    @Test fun sliderSnapsToNearestStop() {
        val n = 7; val w = 700f; val pad = 20f
        assertEquals(pad, stopX(0, n, w, pad))
        assertEquals(w - pad, stopX(6, n, w, pad))
        for (i in 0 until n) assertEquals(i, nearestStop(stopX(i, n, w, pad), n, w, pad))
        val step = (w - 2 * pad) / (n - 1)
        assertEquals(3, nearestStop(stopX(3, n, w, pad) + step * 0.49f, n, w, pad))
        assertEquals(4, nearestStop(stopX(3, n, w, pad) + step * 0.51f, n, w, pad))
        assertEquals(0, nearestStop(-50f, n, w, pad))
        assertEquals(6, nearestStop(w + 80f, n, w, pad))
    }

    @Test fun ultraSettingsPersist() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = ReasoningPrefs(ctx)
        assertEquals(UltraSettings(3, SubagentFloor.High), prefs.ultra())
        prefs.setUltra(UltraSettings(5, SubagentFloor.Max))
        assertEquals(UltraSettings(5, SubagentFloor.Max), ReasoningPrefs(ctx).ultra())
        prefs.setUltra(UltraSettings(9, SubagentFloor.High))
        assertEquals(5, ReasoningPrefs(ctx).ultra().concurrency)
        prefs.setUltra(UltraSettings(0, SubagentFloor.High))
        assertEquals(1, ReasoningPrefs(ctx).ultra().concurrency)
    }

    @Test fun subagentProgressBecomesCollapsibleGroups() {
        val body = JSONObject("""{"sessionId":"s","callId":"call_batch","title":"Ultra · 2 个子代理并行","tasks":[
          {"id":"0","name":"调研 A","status":"done","startedAt":1000,"durationMs":12000,"tokens":{"input":900,"output":300,"reasoning":0},"effort":"high",
           "steps":[{"id":"c1","name":"web_search","args":"{\"query\":\"hoshino\"}","state":"done","startedAt":1100,"ms":800},
                    {"id":"c2","name":"read","args":"{\"file_path\":\"/root/workspace/a.md\"}","state":"done","startedAt":2000,"ms":40}]},
          {"id":"1","name":"调研 B","status":"running","startedAt":1000,"durationMs":0,"tokens":{"input":0,"output":0},"effort":"high",
           "steps":[{"id":"c3","name":"bash","args":"{\"command\":\"ls -la\"}","state":"running","startedAt":3000,"ms":0}]}]}""")
        val ev = UltraProgress.event("s", "tool-7", body)
        assertEquals("ultra:tool-7", ev.id)
        assertEquals(2, ev.tasks.size)
        val a = ev.tasks[0]
        assertEquals(TaskStatus.Done, a.status); assertEquals(1200, a.tokensIn + a.tokensOut); assertEquals("high", a.effort)
        val steps = ultraChildSteps(a)
        assertEquals(listOf("搜索网页", "读取"), steps.map { it.verb })
        assertEquals("a.md", steps[1].target)
        assertEquals(StepState.Done, steps[0].state)
        assertTrue(ultraGroupMeta(a).startsWith("2 步 · "))
        assertTrue(ultraGroupMeta(a).endsWith("tok"))
        val b = ev.tasks[1]
        assertEquals(TaskStatus.Running, b.status)
        assertEquals(StepState.Running, ultraChildSteps(b)[0].state)
        // 步骤流：子代理组取代 subagent_batch 那一步工具调用；组是一步「并行子代理」，在跑
        val tool = ChatItem.Tool("tool-7", "subagent_batch", "subagent_batch", """{"tasks":[{"name":"调研 A","prompt":"x"},{"name":"调研 B","prompt":"y"}]}""", "", ToolStatus.Running)
        val group = ChatItem.Subagents(ev.id, ev.title, false, ev.tasks)
        val entries = StepRules.stream(listOf(tool, group))
        assertEquals(1, entries.size)
        val step = (entries[0] as StreamEntry.StepEntry).step
        assertEquals("并行子代理", step.verb); assertEquals("Ultra · 2 个", step.target); assertEquals(StepState.Running, step.state); assertEquals("1/2 完成", step.meta)
        // 进度没到之前，工具调用本身是一步「派出子代理 2 个并行」
        val alone = (StepRules.stream(listOf(tool))[0] as StreamEntry.StepEntry).step
        assertEquals("派出子代理", alone.verb); assertEquals("2 个并行", alone.target)
        val setLevel = StepRules.tool(ChatItem.Tool("r", "reasoning_level", "reasoning_level", """{"action":"set","level":"ultra"}""", "", ToolStatus.Success), null)
        assertEquals("设置推理等级", setLevel.verb); assertEquals("Ultra", setLevel.target)
        assertTrue(ev is HarnessEvent.SubagentsUpdated)
    }
}
