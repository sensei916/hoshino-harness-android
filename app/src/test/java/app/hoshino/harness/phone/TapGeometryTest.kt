package app.hoshino.harness.phone

import app.hoshino.harness.phone.ocr.OcrLine
import app.hoshino.harness.phone.ocr.OcrMerge
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TapGeometryTest {
    private fun button(id: String, r: PxRect, window: Int = 9) = UiElement(
        ref = id, role = "Button", name = id, bounds = TapGeometry.bounds(r, 1000, 1000),
        px = r.x + r.w / 2, py = r.y + r.h / 2, clickable = true, pixels = r, windowId = window,
    )
    private val parent = button("row", PxRect(0, 80, 1000, 100))
    private val icon = button("info", PxRect(800, 110, 8, 8))
    private fun screen(vararg nodes: UiElement) =
        ScreenSnapshot("id", "test", 1000, 1000, nodes.toList(), density = 1f)
    private fun tap(x: Int, y: Int) = PhoneStep(StepKind.tap, x = x, y = y)
    private fun hit(step: PhoneStep, s: ScreenSnapshot) =
        (StepRunner.resolve(step, s) as StepRunner.Companion.Resolved.Ok).element

    @Test fun displayMappingIsMonotoneAndClampedInBothOrientations() {
        for (size in listOf(1, 346, 461, 540, 720, 1080, 1220, 2400, 2712, 3840)) {
            val pixels = (-1..1000).map { TapGeometry.pixel(it, size) }
            assertEquals(0, pixels.first())
            assertEquals(size - 1, pixels.last())
            assertTrue(pixels.zipWithNext().all { (a, b) -> a <= b })
            for (v in 0..999) {
                assertEquals(v * (size - 1.0) / 999, pixels[v + 1].toDouble(), 0.5)
            }
        }
        val step = PhoneStep.parse(JSONObject("""{"action":"tap","x":0,"y":998.9}"""))
        assertEquals(0 to 2399, TapGeometry.point(step, null, 1080, 2400))
        assertEquals(0 to 1079, TapGeometry.point(step, null, 2400, 1080))
    }

    @Test fun normalizedPointGoesThroughExactlyTheViewportThatShowsTheArrow() {
        var checks = 0
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080, 540 to 1200, 1200 to 540)) {
            val fit = PreviewGeometry.fitViewport(w, h, 539, 817)
            for (zoom in listOf(PreviewZoom.IDENTITY, PreviewZoom.toggle(PreviewZoom.IDENTITY, 354f, 459f, fit, 539, 817))) {
                val preview = PreviewTransform(w, h, 539, 817, zoom)
                for (x in 0..999 step 9) for (y in 0..999 step 9) {
                    val p = TapGeometry.point(tap(x, y), null, w, h)!!
                    val (tx, ty) = preview.toView(p.first, p.second)
                    if (tx !in 0f..539f || ty !in 0f..817f) continue
                    assertEquals(p, preview.toDisplay(tx, ty))
                    checks++
                }
            }
        }
        assertTrue(checks > 50_000)
        assertNull(PreviewTransform(540, 1200, 500, 600).toDisplay(Float.NaN, 100f))
        assertNull(PreviewTransform(2400, 1080, 500, 600).toDisplay(250f, 10f))
        println("291 display/preview round trips: $checks")
    }

    @Test fun aPointInsideAGiantClickableParentDoesNotJumpToItsCentre() {
        val step = tap(38, 93)
        assertEquals(parent, hit(step, screen(parent)))
        assertEquals(38 to 93, TapGeometry.point(step, parent, 1000, 1000))
        assertEquals(500 to 130, TapGeometry.point(step.copy(ref = parent.ref), parent, 1000, 1000))
    }

    @Test fun tinyHitSnapsOnlyOutsideItsExactPixelsAndWithinTheMargin() {
        val screen = screen(parent, icon)
        for (x in 790..817) {
            val step = tap(x, 113)
            val target = hit(step, screen)
            assertEquals(icon, target)
            val expected = if (x in 800..807) x to 113 else 804 to 114
            assertEquals(expected, TapGeometry.point(step, target, 1000, 1000))
        }
        assertEquals(parent, hit(tap(789, 112), screen))
        assertEquals(parent, hit(tap(818, 112), screen))
        assertNull(hit(tap(789, 112), screen(icon)))
        assertEquals(icon, hit(tap(789, 112), screen(icon).copy(density = 2f)))
        assertNull(hit(tap(794, 112).copy(kind = StepKind.type, text = "x"), screen(icon)))
    }

    @Test fun exactNeighbourFrontWindowAndDisabledButtonsWinOverExpansion() {
        val other = button("close", PxRect(817, 110, 8, 8))
        val both = screen(icon, other)
        assertEquals(other, hit(tap(817, 112), both))
        assertEquals(other, hit(tap(814, 112), both))
        assertNull(hit(tap(812, 112), both))
        assertNull(hit(tap(817, 112), screen(icon, other.copy(enabled = false))))
        assertEquals(parent, hit(tap(805, 113), screen(parent, icon.copy(windowId = 7))))
        assertNull(hit(tap(805, 113), screen(icon.copy(enabled = false))))
        val overlay = button("overlap", PxRect(804, 110, 12, 12))
        assertEquals(overlay, hit(tap(808, 111), screen(icon, overlay)))
    }

    @Test fun singlePixelButtonAndOcrLineAreNotRoundedOutOfTheTree() {
        val last = PxRect(1219, 2711, 1, 1)
        val bounds = TapGeometry.bounds(last, 1220, 2712)
        assertEquals(listOf(998, 998, 999, 999), bounds)
        val e = icon.copy(bounds = bounds, pixels = last)
        assertEquals(listOf(e), ScreenCompressor.essential(listOf(e)))
        assertEquals(1219 to 2711, TapGeometry.center(e, 1220, 2712))
        val added = OcrMerge.merge(emptyList(), listOf(
            OcrLine("clipped", 1f, -120, -19, 1, 1), OcrLine("outside", 1f, 1220, 0, 1400, 100),
        ), 1220, 2712).single()
        assertEquals(listOf(0, 0, 1, 1), added.bounds)
        assertEquals(0 to 0, TapGeometry.center(added, 1220, 2712))
        assertEquals(listOf(24, 28, 225, 129), TapGeometry.bounds(PxRect(10, 20, 80, 70), 400, 700))
    }

    @Test fun enabledAndLongClickTargetsAndRotatedScreenStayAddressable() {
        val disabled = parent.copy(name = "info", enabled = false)
        val named = PhoneStep(StepKind.tap, target = "info")
        assertEquals(icon, hit(named, screen(disabled, icon)))
        val long = icon.copy(clickable = false, longClickable = true)
        assertEquals(long, hit(tap(802, 115).copy(kind = StepKind.long_press), screen(long)))
        val before = screen(icon).copy(width = 1080, height = 2400)
        val rotated = before.copy(width = 2400, height = 1080)
        assertTrue(ScreenDiff.render(before, rotated).contains("2400x1080"))
        assertEquals(Effect.done, ActionEffects.of(before, rotated).effect)
        assertEquals(Effect.done, ActionEffects.of(before, before.copy(keyboardShown = true)).effect)
        assertTrue(ScreenDiff.render(before, before.copy(keyboardShown = true)).contains("keyboard shown"))
        assertTrue(ScreenDiff.differs(icon, icon.copy(clickable = false)))
        assertTrue(ScreenDiff.differs(icon, icon.copy(longClickable = true)))
        assertTrue(ScreenDiff.differs(icon, icon.copy(windowId = 10)))
    }
}
