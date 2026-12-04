package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test

class MediaSpecTest {
    @Test fun opValidation() { assertEquals("next", MediaSpec.op(" Next ").getOrThrow()); assertTrue(MediaSpec.op("hack").isFailure) }
    @Test fun vibrateDefaultAndCap() {
        assertArrayEquals(longArrayOf(0, 300), MediaSpec.vibratePattern(null, null))
        assertArrayEquals(longArrayOf(0, 5000), MediaSpec.vibratePattern(99999, null))
        assertArrayEquals(longArrayOf(0, 10), MediaSpec.vibratePattern(1, null))
    }
    @Test fun vibratePatternBudget() {
        val p = MediaSpec.vibratePattern(null, listOf(0, 3000, 100, 3000, 500))
        assertEquals(5000L, p.sum()); assertEquals(4, p.size)
        assertEquals(16, MediaSpec.vibratePattern(null, List(40) { 10L }).size)
        assertEquals(0L, MediaSpec.vibratePattern(null, listOf(-5, 20))[0])
    }
    @Test fun speak() {
        assertTrue(MediaSpec.speakText("  ").isFailure)
        assertEquals(600, MediaSpec.speakText("a".repeat(900)).getOrThrow().length)
    }
    @Test fun seek() {
        assertTrue(MediaSpec.seek(null, null).isFailure)
        val abs = MediaSpec.seek(-5, 10).getOrThrow(); assertEquals(0L, MediaSpec.clampSeek(abs, 100, 1000))
        val rel = MediaSpec.seek(null, -500).getOrThrow()
        assertEquals(0L, MediaSpec.clampSeek(rel, 100, 1000)); assertEquals(1000L, MediaSpec.clampSeek(MediaSpec.seek(null, 9999).getOrThrow(), 100, 1000))
        assertEquals("1:05", MediaSpec.fmt(65_000))
    }
}
