package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test

class AppKnowledgeTest {
    @Test fun dedupBumpsHits() {
        var n = AppKnowledge.add(emptyList(), "howto", "点右下角“我”", 1)
        n = AppKnowledge.add(n, "howto", "  点右下角“我”  ", 2)
        assertEquals(1, n.size); assertEquals(2, n[0].hits); assertEquals(2L, n[0].ts)
    }
    @Test fun capAndRank() {
        var n = emptyList<AppKnowledge.Note>()
        for (i in 1..50) n = AppKnowledge.add(n, "x", "note $i", i.toLong())
        assertEquals(AppKnowledge.MAX_NOTES, n.size)
        n = AppKnowledge.add(n, "pitfall", "note 50", 99)
        assertEquals("note 50", AppKnowledge.ranked(n)[0].text)
    }
    @Test fun forgetAndBlank() {
        val n = AppKnowledge.add(AppKnowledge.add(emptyList(), "howto", "a login", 1), "pitfall", "b captcha", 2)
        assertEquals(1, AppKnowledge.forget(n, "captcha").size)
        assertEquals(2, AppKnowledge.forget(n, " ").size)
        assertTrue(AppKnowledge.add(n, "howto", "   ", 3) == n)
    }
}
