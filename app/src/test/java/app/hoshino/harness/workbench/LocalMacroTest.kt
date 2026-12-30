package app.hoshino.harness.workbench

import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.phone.*
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.workbench.*
import java.io.ByteArrayInputStream
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36])
class LocalMacroTest {
    private val sample="""{"format":"hoshino.hmacro/1","name":"查日程","lane":3,"blocks":[
        {"id":"open","steps":[{"action":"open_app","app":"示例"}]},
        {"id":"check","assert":{"app":"org.example"}},
        {"id":"choose","when":{"text":"工作"},"then":"tab","else":"@end"},
        {"id":"tab","steps":[{"action":"tap","target":"工作"}]}
    ]}"""

    @Test fun cronScheduleRolloversAndBadPatterns() {
        val base=ZonedDateTime.parse("2026-12-31T23:58:00+08:00[Asia/Shanghai]")
        val next=MacroCron("*/15 0-6 * * 1-5").next(base)
        assertEquals("2027-01-01T00:00+08:00[Asia/Shanghai]",next.toString())
        assertEquals(29,MacroCron("0 8 29 2 *").next(base)?.dayOfMonth)
        assertTrue(MacroCron("58 23 31 12 5").matches(base))
        assertNull(MacroCron("0 9 31 2 *").next(base))
        for (expr in listOf("60 * * * *","* 25 * * *","*/0 * * * *","* * * *","* * * * 8")) {
            assertTrue(runCatching{MacroCron(expr)}.isFailure)
        }
        for(p in listOf("(a+)+","a{1,4}","a*","[","a.*.*.*","\\1",""))assertTrue(runCatching{EventPattern(p)}.isFailure)
    }
    @Test fun notificationScopeClipboardAndNetworkAreLocalConditionsOnly() {
        val n=MacroRule(MacroEvent.Notice,"^进度.*完成$","org.example.notes",true).validate()
        assertTrue(n.accepts(MacroEvent.Notice,n.app,"进度全部完成"))
        assertTrue(n.accepts(MacroEvent.Notice,n.app,"进度\n全部完成"))
        assertFalse(n.accepts(MacroEvent.Notice,n.app,"进度验证码完成"))
        assertFalse(n.accepts(MacroEvent.Notice,"org.other","进度全部完成"))
        assertFalse(n.accepts(MacroEvent.Clipboard,"","进度全部完成"))
        val clip=MacroRule(MacroEvent.Clipboard,"草案|提纲","",true).validate()
        assertTrue(clip.accepts(MacroEvent.Clipboard,"","今日草案"))
        assertFalse(clip.accepts(MacroEvent.Clipboard,"","密码 123456 草案"))
        val wifi=MacroRule(MacroEvent.Wifi,"Studio local","",true).validate()
        assertFalse(wifi.accepts(MacroEvent.Wifi,"","Studio local 2"))
        assertTrue(wifi.accepts(MacroEvent.Wifi,"","Studio local"))
        assertFalse(shouldFireTrigger(null,true));assertFalse(shouldFireTrigger(true,true));assertTrue(shouldFireTrigger(false,true))
    }
    @Test fun importedMacrosStayDisabledOnlyOwnerCanActAndRevisionsCannotDrift() {
        val store=MacroStore.isolated(ApplicationProvider.getApplicationContext())
        val saved=store.command("a",JSONObject().put("operation","import").put("content",sample)).getJSONObject("saved")
        val id=saved.getString("id")
        val m=requireNotNull(store.get(id,"a"))
        assertFalse(m.rule.enabled)
        val changed=store.save(m.definition.copy(name="已更新"),"a",id,MacroRule(MacroEvent.Charging,enabled=true),m.version)
        assertTrue(runCatching{store.save(m.definition,"a",id,revision=m.version)}.isFailure)
        assertTrue(runCatching{store.command("b",JSONObject().put("operation","export").put("id",id))}.isFailure)
        assertEquals(0,store.command("b",JSONObject().put("operation","list")).getJSONArray("macros").length())
        val out=store.command("a",JSONObject().put("operation","export").put("id",id)).getString("content")
        assertFalse(out.contains("enabled"));assertFalse(out.contains("Charging"));assertFalse(out.contains("owner"))
        val restored=readMacro(ByteArrayInputStream(out.toByteArray()))
        assertEquals(changed.definition,restored)
        val request=JSONObject().put("operation","trigger").put("id",id).put("revision",changed.version)
            .put("rule",MacroRule(MacroEvent.Clipboard,"项目","",true).json())
        val result=store.command("a",request)
        assertTrue(result.getBoolean("requires_local_enable"))
        assertFalse(store.get(id)!!.rule.enabled)
        assertTrue(runCatching{readMacro(ByteArrayInputStream(ByteArray(66000)))}.isFailure)
        val reopened=MacroStore.isolated(ApplicationProvider.getApplicationContext())
        val privateItem=requireNotNull(reopened.get(id,"a"))
        assertEquals(restored,privateItem.definition)
        assertEquals(restored,MacroDraft.from(privateItem).validate())
        reopened.delete(privateItem)
        assertNull(reopened.get(id))
    }
    @Test fun dispatchIdempotencyAndEmergencyFence() {
        val bus=TriggerBus.of(ApplicationProvider.getApplicationContext())
        val id=UUID.randomUUID().toString()
        val now=System.currentTimeMillis()
        assertTrue(bus.claim(id,now))
        assertFalse(bus.claim(id,now));assertFalse(bus.claim(id,now-1))
        bus.emergency()
        assertFalse(bus.claim(UUID.randomUUID().toString(),now-1))
        assertTrue(bus.claim(id,now+60000))
    }
    @Test fun AndroidPhoneCallbackCanPersistAndListWithoutCreatingADisplay()=runBlocking {
        val controller=PhoneController.of(ApplicationProvider.getApplicationContext())
        val sid=UUID.randomUUID().toString()
        fun req(op:String)=JSONObject().put("action","macro_studio").put("sessionId",sid).put("operation",op)
        val item=controller.handle(req("import").put("content",sample)).getJSONObject("saved")
        val copy=controller.handle(req("list")).getJSONArray("macros")
        assertEquals(1,copy.length());assertEquals(3,copy.getJSONObject(0).getInt("lane"))
        assertEquals(item.getString("id"),copy.getJSONObject(0).getString("id"))
        assertNull(controller.agentDisplayId())
        val listing=controller.handle(JSONObject().put("action","atlas").put("sessionId",sid).put("query","not.an.app"))
        assertEquals(0,listing.getJSONArray("routes").length())
        Unit
    }
}
