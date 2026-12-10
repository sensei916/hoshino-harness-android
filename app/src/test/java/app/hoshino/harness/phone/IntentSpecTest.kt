package app.hoshino.harness.phone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntentSpecTest {
    private fun b(op: String, j: String) = IntentSpec.build(op, JSONObject(j))
    @Test fun urlAddsScheme() = assertEquals("https://a.com/x", b("open_url", """{"url":"a.com/x"}""").getOrThrow().data)
    @Test fun urlRejectsFile() { assertTrue(b("open_url", """{"url":"file:///sdcard/a"}""").isFailure); assertTrue(b("open_url", """{"url":"content://x"}""").isFailure) }
    @Test fun dialKeepsPlus() = assertEquals("tel:+8613800000000", b("dial", """{"number":"+8613800000000"}""").getOrThrow().data)
    @Test fun alarmParsesChinese() { assertEquals(7 to 5, IntentSpec.parseClock("7点5分")); assertEquals(23 to 30, IntentSpec.parseClock("23:30")); assertNull(IntentSpec.parseClock("25:00")) }
    @Test fun alarmExtras() { val s = b("alarm", """{"time":"06:45","label":"起床"}""").getOrThrow(); assertEquals(6, s.extras["android.intent.extra.alarm.HOUR"]); assertEquals(45, s.extras["android.intent.extra.alarm.MINUTES"]) }
    @Test fun timerMinutes() = assertEquals(600, b("timer", """{"minutes":10}""").getOrThrow().extras["android.intent.extra.alarm.LENGTH"])
    @Test fun timerRange() = assertTrue(b("timer", """{"seconds":999999}""").isFailure)
    @Test fun mapEncodes() = assertEquals("geo:0,0?q=%E5%92%96%E5%95%A1%20%E5%BA%97", b("map", """{"query":"咖啡 店"}""").getOrThrow().data)
    @Test fun settingsPage() { assertEquals("android.settings.WIFI_SETTINGS", b("settings", """{"page":"WiFi"}""").getOrThrow().action); assertTrue(b("settings", """{"page":"nope"}""").isFailure) }
    @Test fun rawIntentGuards() { assertTrue(b("intent", """{"action":"android.intent.action.DELETE"}""").isFailure); assertTrue(b("intent", """{"action":"x","data":"file:///a"}""").isFailure)
        assertEquals("v", b("intent", """{"action":"a.B","extras":{"k":"v"}}""").getOrThrow().extras["k"]) }
    @Test fun shareUsesChooser() = assertTrue(b("share", """{"text":"hi"}""").getOrThrow().chooser)
    @Test fun missingParam() = assertTrue(b("sms", """{}""").isFailure)
    @Test fun smsUsesComposerWithNumberAndBody() {
        val s = b("sms", """{"number":"+12025550103","text":"Fictional workflow draft"}""").getOrThrow()
        assertEquals("android.intent.action.SENDTO", s.action)
        assertEquals("smsto:+12025550103", s.data)
        assertEquals(mapOf("sms_body" to "Fictional workflow draft"), s.extras)
    }
    @Test fun emailUsesComposerWithAddressSubjectAndBody() {
        val s = b("email", """{"to":"nobody@example.invalid","subject":"Fictional subject","text":"Fictional workflow draft"}""").getOrThrow()
        assertEquals("android.intent.action.SENDTO", s.action)
        assertEquals("mailto:nobody@example.invalid", s.data)
        assertEquals(mapOf(
            "android.intent.extra.SUBJECT" to "Fictional subject",
            "android.intent.extra.TEXT" to "Fictional workflow draft",
        ), s.extras)
    }
    @Test fun copyHasClip() = assertEquals("abc", b("copy", """{"text":"abc"}""").getOrThrow().clipText)
}
