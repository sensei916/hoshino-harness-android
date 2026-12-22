package app.hoshino.harness.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.21 提速：无事件提前判定、截图降采样、App 经验自动注入。 */
class PhoneSpeedTest {
    private val cells = FrameMath.GRID_W * FrameMath.GRID_H
    private val still = IntArray(cells) { 120 }
    private val other = IntArray(cells) { 10 }

    private suspend fun wait(events: () -> Long, frameAt: (Long) -> IntArray, treeAt: Long = Long.MAX_VALUE, lastEvent: (Long) -> Long = { -10_000 }): Pair<ChangeWait.Result, Long> {
        var now = 0L
        val r = ChangeWait.awaitStableChange(
            now = { now }, sleep = { now += it }, frame = { frameAt(now) }, quietForMs = { now - lastEvent(now) },
            treeChanged = { now >= treeAt }, beforeFrame = still, eventsSinceAction = events,
        )
        return r to now
    }

    @Test fun noEventNoChangeEndsAtNoEventCapInsteadOfFullCap() = runTest {
        val (r, t) = wait(events = { 0 }, frameAt = { still })
        assertFalse(r.changed)
        assertTrue("ended at $t", t in ChangeWait.NO_EVENT_CAP_MS until ChangeWait.CAP_MS)
        // 比原来等满 2.5s 至少省 1.2s
        assertTrue(ChangeWait.CAP_MS - t >= 1_200)
    }

    @Test fun eventsSeenKeepTheFullCap() = runTest {
        // 有事件（比如点击事件）但树和画面没变：仍按原规则等满上限，慢页面不会被误判。
        val (r, t) = wait(events = { 1 }, frameAt = { still })
        assertFalse(r.changed)
        assertTrue(t >= ChangeWait.CAP_MS)
    }

    @Test fun changeBeforeNoEventCapStillReported() = runTest {
        val (r, t) = wait(events = { 0 }, frameAt = { if (it < 300) still else other })
        assertTrue(r.changed)
        assertTrue(t < ChangeWait.NO_EVENT_CAP_MS)
    }

    @Test fun treeChangeWinsOverNoEvents() = runTest {
        val (r, _) = wait(events = { 0 }, frameAt = { still }, treeAt = 200)
        assertTrue(r.changed && r.treeChanged)
    }

    @Test fun shotScaleKeepsAspectAndCapsLongSide() {
        assertEquals(800 to 1024, ShotScale.target(800, 1024))
        val (w, h) = ShotScale.target(1440, 3200)
        assertEquals(1024, h)
        assertEquals(461, w)
        assertEquals(1024 to 461, ShotScale.target(3200, 1440))
        assertEquals(0 to 0, ShotScale.target(0, 0))
        // GPT 512x512 vision tiling: 1080x2400 -> 461x1024 = 2 tiles (425 tokens) vs 576x1280 = 6 tiles (1105 tokens).
        val (gw, gh) = ShotScale.target(1080, 2400)
        assertEquals(461 to 1024, gw to gh)
        assertEquals(2, ShotScale.gptVisionTiles(gw, gh))
        assertEquals(6, ShotScale.gptVisionTiles(576, 1280))
    }

    private fun note(t: String, hits: Int) = AppKnowledge.Note("howto", t, hits.toLong(), hits)

    @Test fun appNotesInjectedOncePerSessionAndApp() {
        val inj = AppNotesInjector(maxNotes = 2)
        val db = mapOf("com.tencent.mm" to ("微信" to listOf(note("a", 1), note("b", 5), note("c", 3))))
        val first = inj.pick("s1", "com.tencent.mm") { db[it] }
        assertNotNull(first)
        assertEquals(listOf("b", "c"), first!!.second.map { it.text })
        assertNull(inj.pick("s1", "com.tencent.mm") { db[it] })
        assertNotNull(inj.pick("s2", "com.tencent.mm") { db[it] })
        assertNull(inj.pick("s1", "com.other") { db[it] })
        assertNull(inj.pick("s1", null) { db[it] })
        inj.forget("s1")
        assertNotNull(inj.pick("s1", "com.tencent.mm") { db[it] })
    }

    @Test fun matchPackageByLabelPackageOrAlias() {
        val all = mapOf(
            AppKnowledge.key("微信") to ("微信" to listOf(note("x", 1))),
            AppKnowledge.key("com.foo.bar") to ("foo" to listOf(note("y", 1))),
        )
        assertEquals("微信", AppKnowledge.matchPackage(all, "com.tencent.mm", "微信")?.first)
        assertEquals("微信", AppKnowledge.matchPackage(all, "com.tencent.mm", null)?.first)
        assertEquals("foo", AppKnowledge.matchPackage(all, "com.foo.bar", "Foo App")?.first)
        assertNull(AppKnowledge.matchPackage(all, "com.none", "none"))
    }

    @Test fun notesJsonHasHint() {
        val j = AppNotesInjector.json("微信", listOf(note("搜索在顶部", 2)))
        assertEquals("微信", j.getString("app"))
        assertEquals(1, j.getJSONArray("notes").length())
        assertTrue(j.getString("hint").contains("phone_app_note_save"))
    }
}
