package app.hoshino.harness.audio

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TuningCurveTest {
    private val neutral = List(10) { 0f }

    @Test fun interpolatesEverySettingAndKeepsBounds() {
        val a = TuningPoint(.2f, neutral)
        val b = TuningPoint(.8f, List(10) { -4f }, -8f, 3.7f, -30f, -6f, 4f)
        val curve = TuningCurve(listOf(a, b))
        assertEquals(a, curve.at(0f))
        assertEquals(b, curve.at(1f))
        val middle = curve.at(.5f)
        assertEquals(-2f, middle.eq[0], .0001f)
        assertEquals(-4f, middle.preamp, .0001f)
        assertEquals(2.35f, middle.ratio, .0001f)
        assertEquals(-24f, middle.threshold, .0001f)
        assertEquals(-3.5f, middle.ceiling, .0001f)
        assertEquals(2f, middle.balance, .0001f)
        assertEquals(curve, TuningCurve.read(curve.json()))
    }

    @Test fun rejectsUnsafeGainMalformedDataAndDuplicateAnchors() {
        assertTrue(runCatching { TuningPoint(0f, neutral, preamp = 1f) }.isFailure)
        assertTrue(runCatching { TuningPoint(0f, neutral, ceiling = 0f) }.isFailure)
        assertTrue(runCatching { TuningPoint(0f, List(10) { Float.NaN }) }.isFailure)
        assertTrue(runCatching { TuningPoint(.2f, neutral.dropLast(1)) }.isFailure)
        val valid = TuningPoint(.2f, neutral)
        assertTrue(runCatching { TuningCurve(listOf(valid, valid.copy(eq = List(10) { 1f }))) }.isFailure)
        val spoofed = valid.json().put("volume","0.2")
        assertTrue(runCatching { TuningCurve.read(JSONArray(listOf(spoofed, valid.copy(volume = 1f).json()))) }.isFailure)
    }

    @Test fun adjustsOnlyTheChosenAnchor() {
        val origin = TuningCurve.preset("quiet")
        val updated = origin.adjusted(1) { it.copy(balance = 2f) }
        assertEquals(origin.anchors.first(), updated.anchors.first())
        assertEquals(origin.anchors.last().copy(balance = 2f), updated.anchors.last())
        assertTrue(runCatching { origin.adjusted(2) { it } }.isFailure)
    }

    @Test fun factoryCurvesNeverPadLowOrHighVolumeAndFlatBypasses() {
        for (level in 0..100) {
            val volume = level / 100f
            for (name in listOf("flat", "quiet", "soft")) {
                val point = TuningCurve.preset(name).at(volume)
                assertEquals(0f, point.inputGain(0), .0001f)
                assertEquals(0f, point.inputGain(1), .0001f)
                assertFalse(point.compressorActive)
                if (name == "flat") {
                    assertFalse(point.shouldProcess(1))
                    assertFalse(point.shouldProcess(2))
                }
            }
        }
        val quiet = TuningCurve.preset("quiet")
        assertTrue(quiet.at(.01f).limiterActive)
        assertTrue(quiet.at(.01f).shouldProcess(2))
        assertFalse(quiet.at(1f).shouldProcess(2))
    }

    @Test fun explicitTrimBalanceCompressionAndPeakLimitAreRetained() {
        val p = TuningPoint(0f, List(10) { if (it < 3) 4f else 0f }, preamp = -1f, balance = -3f)
        assertEquals(-2f, p.inputGain(0), .0001f)
        assertEquals(-5f, p.inputGain(1), .0001f)
        assertEquals(-2f, p.inputGain(0, channels = 1), .0001f)
        assertEquals(-9f, p.copy(preamp = -9f).inputGain(0), .0001f)
        assertTrue(p.limiterActive)
        val flat = TuningCurve.preset("flat").at(.5f)
        assertTrue(flat.copy(ceiling = -5f).shouldProcess(2))
        assertTrue(flat.copy(ratio = 2f).compressorActive)
        assertEquals(1f, TUNING_EXPANDER_RATIO, 0f)
    }

    @Test fun oldFactoryCurvesAreRepairedButCustomSettingsAreNotReset() {
        val oldFlat = TuningPoint(0f, neutral, preamp = -4f, ratio = 1f, ceiling = -2f)
        val oldQuiet = TuningPoint(0f, listOf(1f, 2f, 2f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
            preamp = -4f, ratio = 1.7f, ceiling = -2f)
        val oldSoft = TuningPoint(0f, listOf(-4f, -2f, 0f, 0f, -1f, 0f, 0f, -1f, -1f, -1f),
            preamp = -4f, ratio = 1.7f, ceiling = -2f)
        val cases = listOf(
            "flat" to listOf(oldFlat, oldFlat.copy(volume = 1f)),
            "quiet" to listOf(oldQuiet, oldQuiet.copy(volume = 1f, preamp = -6f,
                eq = listOf(-2f, -1f, 0f, 0f, 0f, 0f, 0f, -1f, -2f, -2f))),
            "soft" to listOf(oldSoft, oldSoft.copy(volume = 1f, preamp = -7f, ratio = 2.3f, ceiling = -3f,
                eq = listOf(-6f, -3f, -1f, 0f, -1f, 0f, 0f, -1f, -3f, -3f))),
        )
        for ((name, anchors) in cases) {
            val original = TuningCurve.read(TuningCurve(anchors).json())
            assertEquals(TuningCurve.preset(name), TuningCurve.refreshFactoryPreset(original))
            val custom = original.adjusted(1) { it.copy(preamp = -10f) }
            assertEquals(custom, TuningCurve.refreshFactoryPreset(custom))
        }
    }
}
