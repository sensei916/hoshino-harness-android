package app.hoshino.harness.core

import org.junit.Assert.*
import org.junit.Test

class StudioDomainTest {
    @Test fun sixAxesClampWithoutPerturbingNeighbors() {
        val base=StudioRadar(listOf(12,28,39,48,62,91))
        val moved=base.moved(1,0.837f).moved(3,3f)
        assertEquals(listOf(12,84,39,100,62,91),moved.values)
        assertEquals(28,base.values[1])
        assertEquals(0,base.moved(0,-0.1f).values[0])
    }
    @Test fun malformedVectorsCannotLeakThroughTheUiBoundary() {
        assertTrue(runCatching { StudioRadar(listOf(0,0)) }.isFailure)
        assertTrue(runCatching { StudioRadar(listOf(0,0,0,0,0,101)) }.isFailure)
        assertTrue(runCatching { StudioRadar(List(6){50}).moved(6,1f) }.isFailure)
        assertTrue(runCatching { StudioRadar(List(6){50}).moved(0,Float.NaN) }.isFailure)
    }
}
