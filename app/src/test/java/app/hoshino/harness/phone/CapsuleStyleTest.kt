package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleStyleTest {
    @Test fun lightAndDarkDiffer() {
        val l = CapsuleStyle.of(false, null); val d = CapsuleStyle.of(true, null)
        assertNotEquals(l.card, d.card)
        assertNotEquals(l.ink, d.ink)
        assertEquals(0xFFFFFFFF.toInt(), l.onAccent)
    }

    @Test fun motionLevels() {
        assertEquals(0f, CapsuleStyle.of(false, "off").motion)
        assertEquals(1f, CapsuleStyle.of(false, "standard").motion)
        assertEquals(1f, CapsuleStyle.of(false, null).motion)
        assertTrue(CapsuleStyle.of(false, "rich").motion > 1f)
        assertTrue(CapsuleStyle.of(false, "subtle").motion < 1f)
    }

    @Test fun bubbleTailCorner() {
        val s = CapsuleStyle.of(false, null)
        val u = s.bubbleRadii(true, 1f); val a = s.bubbleRadii(false, 1f)
        assertEquals(8, u.size)
        assertEquals(6f, u[4]); assertEquals(18f, u[6]) // 用户：右下是尾角
        assertEquals(18f, a[4]); assertEquals(6f, a[6]) // AI：左下是尾角
    }
}
