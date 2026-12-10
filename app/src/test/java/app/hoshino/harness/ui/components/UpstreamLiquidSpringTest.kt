package app.hoshino.harness.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UpstreamLiquidSpringTest {
    @Test fun irregularFrameRetargetingMatchesOriginalTypescript() {
        // Captured from the untouched pinned controls/glass/physics.ts via Node.
        val targets = doubleArrayOf(.82,.82,.45,.45,.74,.74,.74)
        val deltas = doubleArrayOf(.016,.011,.019,.008,.024,.016,.016)
        val points = doubleArrayOf(.261362353877416,.32883220908325,.41327198400841,.43163974607407,
            .50364908277087,.55816751207829,.60546723756724)
        val velocities = doubleArrayOf(5.435393313625141,6.594131115622656,2.77528532831912,1.86718595962238,
            3.49653301761169,3.23107053126521,2.65986794698170)
        val shapes = doubleArrayOf(.01152,.01715904,.02497064832,.02713487496192,
            .03269260897837,.03479713759260,.03629556196593)
        val sim = UpstreamLiquidSpring(.21)
        var stretch = 0.0
        for (i in targets.indices) {
            sim.step(targets[i], 30.0, 1.0, deltas[i])
            stretch = sliderStretch(stretch, sim.velocity, 864.0, deltas[i])
            assertEquals(points[i], sim.x, 1e-11)
            assertEquals(velocities[i], sim.velocity, 1e-11)
            assertEquals(shapes[i], stretch, 1e-11)
        }
        repeat(120) { sim.step(.74,30.0,1.0,1.0 / 60) }
        assertFalse(sim.step(.74,30.0,1.0,1.0 / 60))
        assertEquals(.74, sim.x, 0.0)
        assertEquals(0.0, sim.velocity, 0.0)
    }

    @Test fun reversingDirectionChangesStretchSignWithoutExceedingSourceBounds() {
        val forward = sliderStretch(0.0, 400.0, 1000.0, 1.0)
        val reverse = sliderStretch(forward, -400.0, 1000.0, 1.0)
        assertEquals(.04, forward, 0.0)
        assertEquals(-.04, reverse, 0.0)
    }
}
