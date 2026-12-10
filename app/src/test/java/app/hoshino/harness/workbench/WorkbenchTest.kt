package app.hoshino.harness.workbench

import android.app.Application
import app.hoshino.harness.assistant.cropBounds
import app.hoshino.harness.core.BrowserSession
import app.hoshino.harness.core.providerPresets
import dev.hoshino.bridge.metrics.DshEvent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class WorkbenchTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun preferencesAreOptInAndForgetSurvivesRestart() {
        val dir = folder.newFolder()
        val store = LocalWorkbench(dir)
        store.remember("language", "简体中文")
        assertFalse(store.preferencesEnabled())
        assertEquals(1, store.preferences().size)
        assertTrue(store.agentPreferences().isEmpty())
        assertTrue(runCatching { store.call("preference_save", JSONObject().put("name", "a").put("description", "b")) }.isFailure)
        store.enablePreferences(true)
        store.call("preference_save", JSONObject().put("name", "language").put("description", "日本語"))
        assertEquals("日本語", LocalWorkbench(dir).agentPreferences().single().description)
        store.forgetAll()
        assertTrue(LocalWorkbench(dir).agentPreferences().isEmpty())
    }

    @Test fun agentAndManualTrackerShareStorageAndValidateWrites() {
        val dir = folder.newFolder()
        val zone = ZoneId.systemDefault()
        val day = LocalDate.of(2026, 12, 3)
        val today = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val store = LocalWorkbench(dir, { today })
        val id = store.call("tracker_create", JSONObject("""{"title":"饮水","unit":"ml","target":2000}""")).getString("id")
        store.log(id, 250.0, "早上")
        val record = store.call("tracker_record", JSONObject().put("id", id).put("value", 500))
        assertTrue(record.getBoolean("saved"))
        assertTrue(runCatching { store.log(id, 0.0, "") }.isFailure)
        assertTrue(runCatching { store.log(id, Double.POSITIVE_INFINITY, "") }.isFailure)
        assertEquals(750.0, trackerDays(store.entries(id), day, zone).getValue(day), 0.0)
        assertEquals(750.0, store.call("tracker_read", JSONObject().put("id", id)).getJSONArray("days").getJSONObject(6).getDouble("total"), 0.0)
        store.removeEntry(id, record.getString("id"))
        assertEquals(250.0, LocalWorkbench(dir).entries(id).single().value, 0.0)
        store.removeTracker(id)
        assertTrue(LocalWorkbench(dir).entries(id).isEmpty())
    }

    @Test fun dateBoundariesUseTheLocalDayOnEitherSideOfUtcMidnight() {
        val instant = Instant.parse("2026-12-03T23:40:00Z").toEpochMilli()
        assertEquals(LocalDate.of(2026, 12, 4), workbenchLocalDate(instant, ZoneId.of("Asia/Tokyo")))
        assertEquals(LocalDate.of(2026, 12, 3), workbenchLocalDate(instant, ZoneId.of("America/Los_Angeles")))
    }

    @Test fun onlyFalseToTrueDeviceTransitionQueuesAndNoticeMustMatchSource() {
        val r = LocalTrigger(kind = TriggerKind.Notice, appId = "com.example.mail", keyword = "收据")
        assertTrue(r.matchesNotice("com.example.mail", "十二月收据"))
        assertFalse(r.matchesNotice("com.example.other", "十二月收据"))
        assertFalse(r.matchesNotice("com.example.mail", "哈哈"))
        val battery = r.copy(kind = TriggerKind.LowBattery, percent = 20)
        assertFalse(shouldFireTrigger(null, battery.matches(DeviceTriggerState(null, 20, null))))
        assertTrue(shouldFireTrigger(battery.matches(DeviceTriggerState(null, 21, null)), battery.matches(DeviceTriggerState(null, 20, null))))
        assertFalse(shouldFireTrigger(true, true))
        assertFalse(shouldFireTrigger(true, false))
        assertEquals(triggerSessionId("first"), triggerSessionId("first"))
        assertNotEquals(triggerSessionId("first"), triggerSessionId("second"))
    }

    @Test fun durableUsageUsesProviderModelTimeZoneAndSeparatesCachedCosts() {
        val dir = folder.newFolder()
        val project = File(dir, "project/session").apply { mkdirs() }
        val record = """{"seq":2,"time":"2026-12-03T23:40:00Z","type":"assistant/message","data":{"message":{"source":{"provider":"id--responses","model":"model-a"}},"usage":{"inputTokens":1000000,"outputTokens":500000,"cacheReadTokens":200000,"cacheWriteTokens":100000,"reasoningTokens":100000}}}"""
        File(project, "session.jsonl").writeText("{\"id\":\"same\"}\n$record\n")
        File(project, "session.v2.jsonl").writeText("{\"id\":\"same\"}\n$record\n$record\n{bad\n")
        val zone = ZoneId.of("Asia/Tokyo")
        val date = LocalDate.of(2026, 12, 4)
        val usage = collectUsage(dir, date, zone).single()
        assertEquals(date, usage.day)
        assertEquals(UsageKey("id", "model-a"), usage.key)
        assertEquals(LocalTokens(1_000_000, 500_000, 200_000, 100_000), usage.tokens)
        assertEquals(4.55, UnitPrice(2.0, 4.0, 0.5, 4.5).estimate(usage.tokens), 1e-7)
        assertNull(usageBucket(DshEvent(3, "assistant/attempt", 1, JSONObject()), zone))
    }

    @Test fun usageDoesNotDoubleCountOverlappingAppsAndClampsToToday() {
        val entries = sequenceOf(
            UsageMark("one", "a", 20, true), UsageMark("one", "b", 50, true),
            UsageMark("one", "a", 120, false), UsageMark("one", "b", 180, false),
            UsageMark("two", "screen", 170, true),
        )
        assertEquals(mapOf("one" to 80L, "two" to 30L), foregroundTime(entries, 100, 200))
    }

    @Test fun quietHoursSpanMidnightAndUseLocalTime() {
        val hours = DailyQuietHours(LocalTime.of(22, 30), LocalTime.of(7, 0))
        assertTrue(hours.contains(LocalTime.of(23, 0)))
        assertTrue(hours.contains(LocalTime.of(6, 59)))
        assertFalse(hours.contains(LocalTime.of(7, 0)))
        assertFalse(hours.contains(LocalTime.NOON))
        assertEquals(Instant.parse("2026-12-03T23:00:00Z"), hours.next(ZonedDateTime.parse("2026-12-04T01:00+08:00[Asia/Singapore]")))
    }

    @Test fun screenCropClampsAndDemonstrationProducesAnEditableDraft() {
        val rect = cropBounds(100, 200, 0.9f, 1.2f, 0.1f, -0.3f)!!
        assertEquals(10, rect.left)
        assertEquals(200, rect.bottom)
        assertNull(cropBounds(100, 200, 0.01f, 0.01f, 0.02f, 0.02f))
        val draft = demonstrationPrompt(Walkthrough("com.example", "例子", 0, listOf(RecordedAction("tap", "com.example:id/start")), false))
        assertTrue(draft.contains("com.example:id/start"))
        assertTrue(draft.contains("self_create_skill"))
    }

    @Test fun browserOriginsAndProviderPresetsValidateBoundaries() {
        assertEquals("https://example.com", BrowserSession.origin(BrowserSession.address("EXAMPLE.com/a?token=secret")!!))
        assertNull(BrowserSession.address("content://authority/sensitive"))
        assertNull(BrowserSession.address("https://example.com@evil.test/"))
        assertNull(BrowserSession.address("file:///etc/passwd"))
        assertTrue(providerPresets.size >= 21)
        assertEquals(providerPresets.size, providerPresets.map { it.id }.distinct().size)
        assertTrue(providerPresets.filter { it.baseUrl.startsWith("http:") }.all { it.baseUrl.startsWith("http://127.0.0.1:") })
    }
}
