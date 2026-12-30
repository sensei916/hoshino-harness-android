package app.hoshino.harness.ui.iui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.core.*
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.core.MicroToolWidget
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w390dp-h844dp-port-320dpi")
class LiveSurfaceEntryTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private val session="s-"+UUID.randomUUID()
    private val call="c1"
    private fun render(spec:JSONObject)=LiveSurfaceStore.handle(ui.activity,JSONObject().put("op","render").put("sessionId",session).put("turn",1).put("seq",3).put("callId",call).put("spec",spec))
    private fun pins()=LiveSurfaceStore.pins(ui.activity).filter{it.sessionId==session}
    @Test fun homeWidgetResolvesLocalPinnedCardAndRevokesOnRemoval() {
        render(makeCard("action_checklist"))
        assertTrue(LiveSurfaceStore.pin(ui.activity,session,call,true))
        val key=pins().single()
        val launch=MicroToolWidget.openIntent(ui.activity,key)
        assertFalse(launch.toUri(0).contains(session))
        assertTrue(MicroToolWidget.consume(ui.activity,launch))
        assertEquals(key,MicroToolWidget.requested.value?.key)
        assertFalse(MicroToolWidget.consume(ui.activity,launch))
        assertTrue(LiveSurfaceStore.pin(ui.activity,session,call,false))
        MicroToolWidget.consume(ui.activity,MicroToolWidget.openIntent(ui.activity,key))
        assertNull(MicroToolWidget.requested.value?.key)
        MicroToolWidget.requested.value=null
        assertNull(MicroToolWidget.resolve(ui.activity,"../foreign"))
    }
    @Test fun validatedToolCardRendersAndChecklistAndPinAreDurable(){
        val spec=makeCard("action_checklist")
        val ack=render(spec);assertTrue(ack.getBoolean("rendered"));assertEquals(call,ack.getString("callId"))
        val offer=LiveSurfaceStore.handle(ui.activity,JSONObject().put("op","offerPin").put("sessionId",session).put("turn",1).put("seq",4).put("callId","another").put("sourceCallId",call));assertTrue(offer.getBoolean("offered"));assertTrue(pins().isEmpty())
        ui.setContent{HoshinoTheme{Column(Modifier.verticalScroll(rememberScrollState())){IntelligentUiRenderer(session,call){error("No action expected")}}}}
        ui.waitUntil(10000){ui.onAllNodesWithText("第一项").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("第一项").performClick()
        ui.onNodeWithText("1 / 1  已完成").assertExists()
        ui.onNodeWithText("钉到工作台").performClick()
        ui.runOnIdle{assertTrue(LiveSurfaceStore.read(ui.activity,session,call)!!.state.getBoolean("panel:ok:a"));assertEquals(call,pins().single().callId)}
        assertFails{render(makeCard("tabbed_explorer"))}
        LiveSurfaceStore.clearSession(ui.activity,session);assertNull(LiveSurfaceStore.read(ui.activity,session,call));assertTrue(pins().isEmpty())
    }
    @Test fun aFormCannotReturnWithoutOwnerTapAndNativeConfirmation(){
        render(makeCard("structured_form",""","control":"toggle""""));val captured=mutableListOf<LiveSurfaceAction>()
        ui.setContent{HoshinoTheme{Column(Modifier.verticalScroll(rememberScrollState())){IntelligentUiRenderer(session,call){captured+=it}}}}
        ui.waitUntil(10000){ui.onAllNodesWithText("提交表单").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("提交表单").performClick();ui.onNodeWithText("确认回传到原会话").assertExists()
        ui.runOnIdle{assertTrue(captured.isEmpty())};ui.onNodeWithText("取消").performClick();ui.runOnIdle{assertTrue(captured.isEmpty())}
        ui.onNodeWithText("提交表单").performClick();ui.onNodeWithText("继续回传").performClick()
        ui.runOnIdle{val a=captured.single();assertEquals(session,a.sessionId);assertEquals("send_structured_reply",a.kind);assertFalse(a.payload.getJSONObject("values").getBoolean("a"))}
    }
    private fun assertFails(f:()->Any){assertTrue(runCatching(f).isFailure)}
}
