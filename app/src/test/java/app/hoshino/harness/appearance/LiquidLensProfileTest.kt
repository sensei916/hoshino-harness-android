package app.hoshino.harness.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidLensProfileTest {
    @Test
    fun upstreamRoundedSdfAndBevelKeepSignAndPlateau() {
        val profile = LiquidLensProfile
        assertEquals(-60f, profile.distance(0f, 0f, 120f, 60f, 60f), .0001f)
        assertEquals(0f, profile.distance(120f, 0f, 120f, 60f, 60f), .0001f)
        assertTrue(profile.distance(120f, 60f, 120f, 60f, 60f) > 0f)
        assertEquals(0f, profile.height(0f, 40f), .0001f)
        assertTrue(profile.height(-2f, 40f) < profile.height(-12f, 40f))
        assertEquals(1f, profile.height(-40f, 40f), .0001f)
        assertEquals(1f, profile.bendWeight(0f, 40f), .0001f)
        assertEquals(0f, profile.bendWeight(-15f, 40f), .0001f)
        assertEquals(1f, profile.edgeLight(-1.8f, 1f), .0001f)
        assertEquals(0f, profile.edgeLight(-7f, 1f), .0001f)
    }

    @Test
    fun aRealSignedDistanceMaskAndDirectionalHighlightsAreUsedByFallback() {
        val m = LiquidMaterial.create(0xFF27282B.toInt(), 0xFF1C1D21.toInt(), true, true, true)
        val key = SoftwareKey.of(LensGeometry(144f, 48f, LensCorners.uniform(24f)), m)
        val outside = LiquidLensProfile.rgba(key.halfX, key.halfY, key)
        val center = LiquidLensProfile.rgba(0f, 0f, key)
        val highlight = LiquidLensProfile.rgba(key.halfX - 1.8f * key.rim, 0f, key)
        assertEquals(0, outside ushr 24)
        assertEquals(158, center ushr 24)
        assertTrue((highlight ushr 24) >= 250)
        assertTrue((highlight and 255) > (center and 255) + 24)
    }

    @Test
    fun localTrackInputsAreRefractedWithoutReplacingTheWholeKnob() {
        val track = LensUnderlay(0xFF0068FF.toInt(), 0xFFBA2828.toInt(), split = .5f, opacity = .85f)
        val m = LiquidMaterial.create(0x80F9FAFC.toInt(), 0xFFE2E4E9.toInt(), false, false, true, track)
        val key = SoftwareKey.of(LensGeometry(120f, 120f, LensCorners.uniform(60f)), m)
        val left = LiquidLensProfile.rgba(-18f, 0f, key)
        val right = LiquidLensProfile.rgba(18f, 0f, key)
        val above = LiquidLensProfile.rgba(0f, -26f, key)
        assertEquals(128, left ushr 24)
        assertTrue((left and 255) > ((left ushr 16) and 255) + 30)
        assertTrue(((right ushr 16) and 255) > (right and 255) + 30)
        assertTrue(kotlin.math.abs(((above ushr 16) and 255) - (above and 255)) < 20)
    }

    @Test fun subduedAuthoredAccentCanTransmitWithoutChangingItsSemanticRim() {
        val blue = 0xFF354E6A.toInt()
        val tint = LiquidMaterial.create(blue, 0xFFE2E4E9.toInt(), true, true, true, translucentTint = true)
        assertFalse(tint.neutral)
        assertEquals(blue, tint.frostedEdge)
        assertEquals(.68f, tint.centerCoverage, 0f)
        val inverted = LiquidMaterial.create(blue, 0xFFE2E4E9.toInt(), false, true, true, translucentTint = true)
        assertEquals(1f, inverted.centerCoverage, 0f)
    }

    @Test
    fun semanticColorDoesNotMeltIntoTheNeutralLensPalette() {
        val danger = 0xFFD8282B.toInt()
        val m = LiquidMaterial.create(danger, 0xFFE2E4E9.toInt(), false, false, true)
        assertFalse(m.neutral)
        assertEquals(danger, m.frostedEdge)
        val inverted = LiquidMaterial.create(0xFFF3F3F5.toInt(), 0xFF1C1D21.toInt(), true, false, true)
        assertFalse(inverted.neutral)
    }
}
