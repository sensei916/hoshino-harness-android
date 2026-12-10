package app.hoshino.harness.ui.components

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class GlassMenuFlightTest {
    @Test fun realBoundaryReversesWithoutJumpAndNoStaleOwnerCanCloseIt() {
        val flight = GlassMenuFlight().apply { viewport = Rect(15f, 25f, 900f, 1400f) }
        val a = Rect(660f, 115f, 698f, 153f)
        val b = Rect(620f, 158f, 842f, 427f)
        val owner = Any()
        assertTrue(flight.open(owner, a, b))
        assertEquals(0f, flight.progress)
        repeat(120) { flight.step(.016, 1f) }
        assertEquals(1f, flight.progress)
        flight.close(Any(), a)
        assertTrue(flight.pose!!.opening)
        flight.close(owner, a)
        repeat(7) { flight.step(.016, 1f) }
        val frame = flight.progress
        assertTrue(frame > 0f && frame < 1f)
        assertTrue(flight.open(owner, a, b))
        assertEquals(frame, flight.progress)
        flight.close(owner, a)
        repeat(120) { flight.step(.016, 1f) }
        assertNull(flight.pose)
        assertEquals(0f, flight.progress)
    }

    @Test fun vanishedAnchorAndReducedMotionDoNotStrandTheFlight() {
        val f = GlassMenuFlight().apply { viewport = Rect(0f,0f,500f,700f) }
        val o = Any()
        val a = Rect(30f,40f,70f,80f)
        val b = Rect(35f,80f,180f,270f)
        assertTrue(f.open(o,a,b))
        assertFalse(f.step(.016,0f))
        assertEquals(1f,f.progress)
        f.close(o,null)
        assertNull(f.pose)
        assertFalse(f.open(o,a.translate(androidx.compose.ui.geometry.Offset(0f,-400f)),b))
    }

    @Test fun measuredReflowPreservesTheVisibleFrameBeforeSettlingOnTheNewPane() {
        val f = GlassMenuFlight().apply { viewport = Rect(0f, 0f, 500f, 800f) }
        val a = Rect(70f, 520f, 110f, 560f)
        val b = Rect(80f, 220f, 350f, 515f)
        val a2 = Rect(70f, 340f, 110f, 380f)
        val b2 = Rect(80f, 65f, 325f, 330f)
        val o = Any()
        assertTrue(f.open(o, a, b, 2f))
        repeat(9) { f.step(.016, 1f) }
        val first = f.shape(2f)!!
        assertTrue(f.open(o, a2, b2, 2f))
        assertEquals(first.box.nativeRect(), f.shape(2f)!!.box.nativeRect())
        assertEquals(first.radius, f.shape(2f)!!.radius, 1e-8)
        assertFalse(f.inputReady)
        repeat(50) { f.step(.016, 1f) }
        assertEquals(b2, f.shape(2f)!!.box.nativeRect())
        assertTrue(f.inputReady)
        // A second keyboard move during close does not jump in its first frame either.
        val beforeClose = f.shape(2f)!!
        f.close(o, a, density = 2f)
        assertEquals(beforeClose.box.nativeRect(), f.shape(2f)!!.box.nativeRect())
        repeat(50) { f.step(.016, 1f) }
        assertNull(f.pose)
    }

    @Test fun settledMenuWakesForReflowAndRepeatedRetargetsDoNotJump() {
        val f = GlassMenuFlight().apply { viewport = Rect(0f, 0f, 500f, 800f) }
        val a = Rect(70f, 520f, 110f, 560f)
        val b = Rect(80f, 220f, 350f, 515f)
        val o = Any()
        assertTrue(f.open(o, a, b))
        repeat(60) { f.step(.016, 1f) }
        assertFalse(f.step(.016, 1f))
        for (i in 1..4) {
            val target = b.translate(androidx.compose.ui.geometry.Offset(0f, -12f * i))
            val before = f.shape(1f)!!.box.nativeRect()
            val epoch = f.layoutEpoch
            assertTrue(f.open(o, a, target))
            assertTrue(f.layoutEpoch > epoch)
            assertEquals(before, f.shape(1f)!!.box.nativeRect())
            assertTrue(f.step(.016, 1f))
        }
        assertFalse(f.step(.016, 0f))
        assertEquals(b.translate(androidx.compose.ui.geometry.Offset(0f, -48f)), f.shape(1f)!!.box.nativeRect())
        assertTrue(f.inputReady)
    }

    // Values produced by executing engine.ts and the grow sections of glass-popup.tsx,
    // including a mid-open close, a mid-close reopen, overshoot, and final landing.
    @Test fun growMotionMatchesThePinnedWebThroughTwoInterruptions() {
        val expected = mapOf(
            0 to doubleArrayOf(0.027515013730516236, 3.201531679601773, 0.0, 7.960776271169106, 196.5737590939752, 48.928294915664495, 242.9916731519319, 20.01331064439391),
            5 to doubleArrayOf(0.42038670633753705, 6.375729402213315, 0.004851844296454992, 6.21655461583007, 92.64522338202747, 90.20820742535489, 218.2211413242138, 28.105136396698832),
            11 to doubleArrayOf(0.8638305292661439, 2.69803497562607, 0.9850583207840102, 3.1117746540040514, 19.944835475564332, 163.68799985523768, 200.89358772992725, 23.455322117064576),
            12 to doubleArrayOf(0.8466304849395625, -4.0695465913843325, 0.8517249874506769, 3.2474935659480764, 21.61036273412782, 160.47598560589577, 201.29055277600975, 23.38652193975825),
            15 to doubleArrayOf(0.5352163588121329, -7.780783885149148, 0.17984599009787716, 5.499122719676784, 68.6446168245526, 107.18742896764951, 212.50078950222496, 29.989049980689707),
            16 to doubleArrayOf(0.44704673277987383, -3.4778869121342533, 0.024894612684384337, 6.05622789328595, 86.7926282168173, 94.00260652556585, 216.82622226929323, 28.932465562046406),
            18 to doubleArrayOf(0.4289702727006054, 1.6783856825176926, 0.009682295206084015, 6.165366471403246, 90.74287321295029, 91.41966017678983, 217.76773143935603, 28.393320649489382),
            33 to doubleArrayOf(0.9756635351835924, 0.7406319118116543, 1.0, 2.2034264110251627, 12.50532326741505, 185.18557493907133, 199.1204397424927, 23.90265414073437),
            45 to doubleArrayOf(1.00478472192587, -0.042116570511315565, 1.0, 1.9712916684447777, 11.076548668307069, 190.67943051347356, 198.77990279141, 24.0),
            46 to doubleArrayOf(0.8838922616852184, -7.983541277137469, 0.7916666666666666, 2.952104975006364, 18.156518285431034, 167.46684892484924, 200.46735668979187, 23.535569046740875),
            61 to doubleArrayOf(0.003813560924306893, -0.2280789936975781, 0.0, 7.9975338799454825, 203.82372035894625, 48.058364841290256, 244.71964319436026, 20.000115991288585),
            62 to doubleArrayOf(0.0, 0.0, 0.0, 8.0, 205.0, 48.0, 245.0, 20.0),
        )
        val spring = MenuGrow.Clock()
        val tick = doubleArrayOf(.016,.008,.025,.011)
        val a = MenuGrow.Box(8.0,205.0,48.0,245.0)
        val b = MenuGrow.Box(2.0,12.0,190.0,199.0)
        for (i in 0 until 75) {
            spring.step(i < 12 || i in 16 until 46, tick[i % 4])
            val f = MenuGrow.frame(a, b, 24.0, 1.0, spring.position)
            val sample = doubleArrayOf(spring.position,spring.velocity,spring.ink,
                f.box.l,f.box.t,f.box.r,f.box.b,f.radius)
            expected[i]?.let { assertArrayEquals("sample $i", it, sample, 1e-9) }
        }
    }

    @Test fun mirroredLeftRightAndDensityUseTheSameAxisProgress() {
        val a = MenuGrow.Box(8.0,205.0,48.0,245.0)
        val b = MenuGrow.Box(2.0,12.0,190.0,199.0)
        fun mirror(v: MenuGrow.Box) = MenuGrow.Box(300-v.r,v.t,300-v.l,v.b)
        fun scale(v: MenuGrow.Box) = MenuGrow.Box(3*v.l,3*v.t,3*v.r,3*v.b)
        for (p in listOf(0.0,.21,.61,1.003,1.0)) {
            val f = MenuGrow.frame(a,b,24.0,1.0,p)
            val m = MenuGrow.frame(mirror(a),mirror(b),24.0,1.0,p)
            val high = MenuGrow.frame(scale(a),scale(b),72.0,3.0,p)
            assertEquals(mirror(f.box).l, m.box.l, 1e-8)
            assertEquals(mirror(f.box).r, m.box.r, 1e-8)
            assertEquals(3.0*f.box.b, high.box.b, 1e-8)
            assertEquals(3.0*f.radius, high.radius, 1e-8)
        }
        val right = MenuGrow.frame(MenuGrow.Box(0.0,0.0,40.0,40.0),MenuGrow.Box(50.0,0.0,150.0,100.0),24.0,1.0,.5)
        assertTrue(right.box.l / 50.0 > (right.box.b - 40.0) / 60.0)
    }
}
