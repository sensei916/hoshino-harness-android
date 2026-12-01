package app.hoshino.harness.phone

import app.hoshino.harness.phone.NotificationDigest.Row
import org.junit.Assert.*
import org.junit.Test

class NotificationDigestTest {
    private fun r(k: String, app: String, t: String, x: String = "", w: Long = 1, ongoing: Boolean = false, clr: Boolean = true) =
        Row(k, "pkg.$app", app, t, x, w, ongoing, clr)

    @Test fun redactsCard() = assertEquals("卡 **** **** **** 3456", NotificationDigest.redact("卡 1234 5678 9012 3456"))
    @Test fun findsCode() { assertEquals("482913", NotificationDigest.findCode("您的验证码是482913，5分钟有效")); assertNull(NotificationDigest.findCode("明天 10000 步")) }
    @Test fun filterHidesOngoingAndSorts() {
        val rows = listOf(r("a", "微信", "张三", "hi", 1), r("b", "微信", "李四", "yo", 5), r("c", "音乐", "播放中", "", 9, ongoing = true))
        val f = NotificationDigest.filter(rows, "微信", null, false, 10)
        assertEquals(listOf("b", "a"), f.map { it.key })
        assertEquals(3, NotificationDigest.filter(rows, null, null, true, 10).size)
    }
    @Test fun queryMatchesText() = assertEquals(1, NotificationDigest.filter(listOf(r("a", "X", "t", "快递到了")), null, "快递", false, 5).size)
    @Test fun dismissSkipsOngoingAndUnclearable() {
        val rows = listOf(r("a", "微信", "x"), r("b", "微信", "y", ongoing = true), r("c", "微信", "z", clr = false), r("d", "淘宝", "w"))
        assertEquals(listOf("a", "d"), NotificationDigest.toDismiss(rows, null, null).map { it.key })
        assertEquals(listOf("a"), NotificationDigest.toDismiss(rows, null, "微信").map { it.key })
        assertEquals(listOf("d"), NotificationDigest.toDismiss(rows, "d", null).map { it.key })
    }
    @Test fun byAppCounts() = assertEquals("微信" to 2, NotificationDigest.byApp(listOf(r("a", "微信", ""), r("b", "微信", ""), r("c", "淘宝", ""))).first())
}
