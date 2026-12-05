package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test

class LocationSpecTest {
    @Test fun ops() { assertTrue(LocationSpec.op("Locate").isSuccess); assertTrue(LocationSpec.op("fly").isFailure) }
    @Test fun distanceBeijingShanghai() {
        val d = LocationSpec.distanceM(39.9042 to 116.4074, 31.2304 to 121.4737)
        assertEquals(1_067_000.0, d, 8_000.0)
        assertEquals(0.0, LocationSpec.distanceM(1.0 to 1.0, 1.0 to 1.0), 0.001)
    }
    @Test fun bearingAndCompass() {
        assertEquals(90.0, LocationSpec.bearing(0.0 to 0.0, 0.0 to 10.0), 0.01)
        assertEquals(0.0, LocationSpec.bearing(0.0 to 0.0, 10.0 to 0.0), 0.01)
        assertEquals("东", LocationSpec.compass(92.0)); assertEquals("北", LocationSpec.compass(359.0)); assertEquals("西南", LocationSpec.compass(225.0))
    }
    @Test fun pointValidation() {
        assertTrue(LocationSpec.point(31.0, 121.0).isSuccess)
        assertTrue(LocationSpec.point(91.0, 0.0).isFailure); assertTrue(LocationSpec.point(null, 0.0).isFailure)
    }
    @Test fun prettyDistance() { assertEquals("850 米", LocationSpec.prettyDistance(850.0)); assertEquals("1.5 公里", LocationSpec.prettyDistance(1500.0)) }
    @Test fun sensorAliases() {
        assertEquals("step_counter", LocationSpec.canonicalSensor("步数")); assertEquals("light", LocationSpec.canonicalSensor("LUX")); assertEquals("", LocationSpec.canonicalSensor("x"))
    }
    @Test fun permissions() {
        assertEquals(emptyList<String>(), LocationSpec.missing("locate", setOf(LocationSpec.COARSE)))
        assertEquals(listOf(LocationSpec.FINE, LocationSpec.COARSE), LocationSpec.missing("locate", emptySet()))
        assertEquals(listOf(LocationSpec.ACTIVITY), LocationSpec.missing("sensor", emptySet(), "steps"))
        assertTrue(LocationSpec.missing("sensor", emptySet(), "light").isEmpty())
    }
    @Test fun headingFlatPhoneFacingNorth() {
        // 手机平放顶端指北：重力 (0,0,9.8)，磁场指北 y 正 + 向下 z 负
        val h = LocationSpec.headingFrom(floatArrayOf(0f, 0f, 9.8f), floatArrayOf(0f, 25f, -40f))
        assertNotNull(h); assertTrue(h!! < 1.0 || h > 359.0)
        val e = LocationSpec.headingFrom(floatArrayOf(0f, 0f, 9.8f), floatArrayOf(-25f, 0f, -40f))
        assertEquals(90.0, e!!, 1.0)
    }
    @Test fun timeoutClamp() { assertEquals(2000, LocationSpec.timeoutMs(1)); assertEquals(60000, LocationSpec.timeoutMs(999999)); assertEquals(15000, LocationSpec.timeoutMs(null)) }
}
