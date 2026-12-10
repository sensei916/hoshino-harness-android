package app.hoshino.harness.core

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M3.5 render self-check: compact geometry codes, probe parsing and the vision image budget. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class RenderInspectTest {
    private fun svg(body: String) = OfflineRender.inspectSvg("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">$body</svg>")

    @Test fun shapesInsideTheViewBoxPass() {
        assertEquals(emptyList<String>(), svg("<rect x=\"0\" y=\"0\" width=\"100\" height=\"100\"/><line x1=\"0\" y1=\"0\" x2=\"100\" y2=\"100\"/><polygon points=\"10,10 90,10 50,90\"/><text x=\"10\" y=\"50\">hi</text>"))
    }

    @Test fun clippedShapesGetTheirOwnCodes() {
        assertEquals(listOf("SVG_SHAPE_CLIPPED"), svg("<rect x=\"60\" y=\"10\" width=\"50\" height=\"10\"/>"))
        assertEquals(listOf("SVG_LINE_CLIPPED"), svg("<line x1=\"-5\" y1=\"0\" x2=\"50\" y2=\"50\"/>"))
        assertEquals(listOf("SVG_TEXT_CLIPPED"), svg("<text x=\"10\" y=\"120\">below</text>"))
        assertEquals(listOf("SVG_WHEEL_CLIPPED"), svg("<circle class=\"wheel\" cx=\"95\" cy=\"50\" r=\"10\"/>"))
    }

    @Test fun transformedGeometryIsLeftToVisualReview() {
        assertEquals(emptyList<String>(), svg("<g transform=\"scale(0.5)\"><rect x=\"150\" y=\"0\" width=\"40\" height=\"40\"/></g>"))
    }

    @Test fun missingViewBoxAndInvalidDocuments() {
        assertEquals(listOf("SVG_VIEWBOX_MISSING"), OfflineRender.inspectSvg("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"5\" height=\"5\"/></svg>"))
        assertEquals(listOf("SVG_INVALID"), OfflineRender.inspectSvg("<!DOCTYPE svg><svg/>"))
        assertEquals(listOf("SVG_INVALID"), OfflineRender.inspectSvg("<svg viewBox=\"0 0 1 1\"><g></svg>"))
    }

    @Test fun probeResultsAreParsedStrictly() {
        val raw = org.json.JSONObject.quote("""{"findings":["HTML_HORIZONTAL_OVERFLOW","HTML_TEXT_CLIPPED:3","<script>"],"cssWidth":390,"cssHeight":844}""")
        assertEquals(OfflineRender.Geometry(listOf("HTML_HORIZONTAL_OVERFLOW", "HTML_TEXT_CLIPPED:3"), 390, 844), OfflineRender.parseGeometry(raw))
        assertEquals(listOf("HTML_PROBE_FAILED"), OfflineRender.parseGeometry("null").findings)
        assertEquals(listOf("HTML_PROBE_FAILED"), OfflineRender.parseGeometry("\"not json\"").findings)
        assertEquals(listOf(OfflineRender.Viewport("phone", 390, 844), OfflineRender.Viewport("desktop", 1280, 800)), OfflineRender.responsiveViewports)
    }

    @Test fun visionImagesNeverExceed1024px() {
        assertEquals(800 to 600, OfflineRender.visionSize(800, 600))
        assertEquals(1024 to 512, OfflineRender.visionSize(2048, 1024))
        assertEquals(256 to 1024, OfflineRender.visionSize(1000, 4000))
        assertTrue(OfflineRender.VISION_MAX_BYTES == 256 * 1024)
    }
}
