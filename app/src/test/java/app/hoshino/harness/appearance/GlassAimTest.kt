package app.hoshino.harness.appearance

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GlassAimTest {
    @Test fun upstreamHalfDegreeAimAndBoundedFade() {
        fun angle(deg: Double) = GlassAim.from((100 * cos(deg * PI / 180)).toFloat(), (100 * sin(deg * PI / 180)).toFloat(), 1f)
        assertEquals(angle(10.01), angle(10.20))
        assertNotEquals(angle(10.20), angle(10.40))
        assertEquals(.2f, GlassAim.advance(0f, true, .8f), .00001f)
        var p = 0f
        repeat(58) { p = GlassAim.advance(p, true, 1f / 60f) }
        assertTrue(p < 1f)
        assertEquals(1f, GlassAim.advance(p, true, 1f / 60f))
        p = 1f
        repeat(59) { p = GlassAim.advance(p, false, 1f / 60f) }
        assertEquals(0f, p)
        assertSame(GlassAim.Rest, GlassAim.from(Float.NaN, 0f, 1f))
        assertSame(GlassAim.Rest, GlassAim.from(-8f, 2f, 0f))
    }
}
