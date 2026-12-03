package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test

class DataSpecTest {
    @Test fun limitClamps() { assertEquals(20, DataSpec.limit(null)); assertEquals(1, DataSpec.limit(-5)); assertEquals(200, DataSpec.limit(9999)) }
    @Test fun digitsKeepsPlus() { assertEquals("+8613800001111", DataSpec.digits(" +86 138-0000 1111 ")); assertEquals("1380000", DataSpec.digits("138 0000")) }
    @Test fun sameNumberIgnoresPrefix() { assertTrue(DataSpec.sameNumber("+86 138 0000 1111", "13800001111")); assertFalse(DataSpec.sameNumber("13800001111", "13900001111")); assertFalse(DataSpec.sameNumber("", "123")); assertTrue(DataSpec.sameNumber("10086", "10086")); assertFalse(DataSpec.sameNumber("1111", "13800001111")) }
    @Test fun callTypes() { assertEquals("missed", DataSpec.callType(3)); assertEquals("other", DataSpec.callType(99)); assertEquals(3, DataSpec.callTypeCode("未接")); assertNull(DataSpec.callTypeCode("all")); assertNull(DataSpec.callTypeCode(null)) }
    @Test fun smsBoxes() { assertEquals("content://sms/inbox", DataSpec.smsUri("Inbox")); assertEquals("content://sms/sent", DataSpec.smsUri("已发送")); assertEquals("content://sms", DataSpec.smsUri(null)) }
    @Test fun calendarRangeDefaults() { val (a, b) = DataSpec.calendarRange(null, null, 1000); assertEquals(1000L, a); assertEquals(1000 + 7 * DataSpec.DAY, b) }
    @Test fun calendarRangeSwapsAndCaps() {
        val (a, b) = DataSpec.calendarRange(5000, 1000, 0); assertEquals(1000L, a); assertEquals(5000L, b)
        val (_, c) = DataSpec.calendarRange(0, 400 * DataSpec.DAY, 0); assertEquals(90 * DataSpec.DAY, c)
    }
    @Test fun eventTimes() {
        assertTrue(DataSpec.eventTimes(null, null).isFailure); assertEquals(3_601_000L, DataSpec.eventTimes(1000, null).getOrThrow().second)
        assertTrue(DataSpec.eventTimes(5000, 1000).isFailure); assertTrue(DataSpec.eventTimes(1, 40 * DataSpec.DAY).isFailure)
    }
    @Test fun likeEscapes() = assertEquals("%a\\%b\\_c%", DataSpec.like(" a%b_c "))
    @Test fun missingPerms() {
        assertEquals(listOf("android.permission.READ_SMS"), DataSpec.missing("sms", emptySet())); assertTrue(DataSpec.missing("sms", setOf("android.permission.READ_SMS")).isEmpty())
        assertEquals(2, DataSpec.missing("calendar_add", emptySet()).size); assertEquals(6, DataSpec.ALL_PERMS.size)
    }
    @Test fun durations() { assertEquals("45s", DataSpec.fmtDuration(45)); assertEquals("2m5s", DataSpec.fmtDuration(125)); assertEquals("1h1m", DataSpec.fmtDuration(3700)); assertEquals("0s", DataSpec.fmtDuration(0)) }
}
