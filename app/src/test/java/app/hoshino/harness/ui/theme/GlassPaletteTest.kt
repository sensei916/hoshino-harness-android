package app.hoshino.harness.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLensProfile
import app.hoshino.harness.appearance.LiquidMaterial
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.appearance.SoftwareKey
import app.hoshino.harness.appearance.allowsLiquidSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassPaletteTest {
    @Test fun theMaterialDoesNotReplaceAnyReadingTokens() {
        val oled = DarkHoshinoColors.copy(bg = Color.Black, surface = Color.Black, surface2 = Color(0xFF101012))
        for (base in listOf(LightHoshinoColors, DarkHoshinoColors, oled)) {
            val p = glassPalette(base)
            assertEquals(base, p.copy(bg = base.bg))
            assertEquals(if (base.isDark) Color.Black else Color.White, p.bg)
            for (paper in listOf(p.bg, p.surface, p.fill, p.answer)) {
                for (ink in listOf(p.text, p.text2)) assertLegible(ink, paper)
            }
        }
    }

    @Test fun glassIsAnExplicitSurfacePermission() {
        assertFalse(allowsLiquidSurface(true, LiquidSurface.AmbientChrome))
        for (spot in LiquidSurface.entries.filter { it != LiquidSurface.AmbientChrome }) {
            assertTrue(allowsLiquidSurface(true, spot))
            assertFalse(allowsLiquidSurface(false, spot))
        }
    }

    @Test fun composerBandCannotTintTheCenterEvenDuringTravel() {
        val g = LensGeometry(900f, 260f, LensCorners.uniform(62f))
        for (dark in listOf(false, true)) {
            val m = LiquidMaterial.create(
                if (dark) 0xbb000000.toInt() else 0xa6ffffff.toInt(),
                if (dark) 0xff4c505a.toInt() else 0xffd3d6dd.toInt(),
                pageDark = dark, darkFace = dark, raised = false,
            ).copy(edgeWidthPx = 21f)
            for (progress in listOf(0f, .55f, 1f)) {
                val key = SoftwareKey.of(g, m, progress)
                assertEquals(0, LiquidLensProfile.rgba(0f, 0f, key))
                assertEquals(0, LiquidLensProfile.rgba(0f, -key.halfY + 21f / g.unit, key))
                assertTrue((LiquidLensProfile.rgba(0f, -key.halfY + 2f / g.unit, key) ushr 24) > 10)
            }
        }
    }

    private fun assertLegible(text: Color, surface: Color) {
        val t = text.luminance()
        val s = surface.luminance()
        val ratio = (maxOf(t, s) + 0.05f) / (minOf(t, s) + 0.05f)
        assertTrue("Contrast $ratio between $text and $surface", ratio >= 4.5f)
    }
}
