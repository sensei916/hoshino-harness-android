package app.hoshino.harness.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FullscreenPreviewTest {
    @Test fun supportsVisualAndTextButNotMedia() {
        assertTrue(FullscreenPreview.supports("chart.PNG"))
        assertTrue(FullscreenPreview.supports("report.pdf"))
        assertTrue(FullscreenPreview.supports("page.html"))
        assertFalse(FullscreenPreview.supports("clip.mp4"))
        assertFalse(FullscreenPreview.supports("noext"))
        assertTrue(FullscreenPreview.isVisual("a.webp"))
        assertFalse(FullscreenPreview.isVisual("a.svg"))
    }

    @Test fun scaleIsClampedAndOffsetResetsAtOneX() {
        assertEquals(1f, FullscreenPreview.clampScale(0.3f))
        assertEquals(8f, FullscreenPreview.clampScale(20f))
        assertEquals(0f, FullscreenPreview.clampOffset(300f, 1f, 1000f))
        assertEquals(500f, FullscreenPreview.clampOffset(9999f, 2f, 1000f))
        assertEquals(-500f, FullscreenPreview.clampOffset(-9999f, 2f, 1000f))
        assertEquals(120f, FullscreenPreview.clampOffset(120f, 3f, 1000f))
    }
}
