package app.hoshino.harness.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamDialogEntranceTest {
    @Test fun sourceKeyframesAndInterpolatedMidpoints() {
        val model = UpstreamDialogEntrance
        val source = listOf(
            -1f to .92f, 0f to .92f, 15f to .92376f, 120f to .98016f,
            240f to 1.00752f, 315f to 1.00472f, 480f to .99928f,
            570f to .9996f, 600f to 1f, 1000f to 1f,
        )
        for ((ms, scale) in source) assertEquals("at $ms ms", scale, model.scaleAt(ms), 1e-6f)
        assertTrue(model.scaleAt(240f) > 1f)
        assertTrue(model.scaleAt(480f) < 1f)
    }

    @Test fun sourceCssEaseOutSettlesWellBeforeScale() {
        val model = UpstreamDialogEntrance
        val source = listOf(0f to 0f, 50f to .378138f, 100f to .684643f, 150f to .906535f, 200f to 1f, 600f to 1f)
        for ((ms, alpha) in source) assertEquals("at $ms ms", alpha, model.alphaAt(ms), 1e-5f)
        assertTrue(model.scaleAt(200f) > 1f)
    }
}
