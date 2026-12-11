package app.hoshino.harness.ui.studio

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.theme.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream

/** Runs production Compose screens with bounded fixture transport. No claim of device FPS,
 * actual provider results or an installed APK. Node transport is covered by integration tests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w390dp-h844dp-port-320dpi")
class CustomAiStudioUiTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun draft()=obj("id" to "ai-demo","version" to 1,"name" to "审阅员","description" to "先查证据",
        "radar" to JSONArray(listOf(50,40,30,20,80,70)), "rules" to JSONArray(),
        "layers" to JSONArray(layerNames.keys.map{obj("key" to it,"enabled" to true,"locked" to false,"text" to "")}),
        "primary" to obj("providerId" to "local","modelId" to "one"),"fallback" to JSONArray(),"reasoning" to "medium",
        "outputCap" to null,"encrypted" to false,"capabilities" to obj("files" to "read","network" to "off","device" to "off","mcp" to "off","plugins" to "off"),
        "isolated" to false,"mounts" to JSONArray(),"memory" to "none","triggerIds" to JSONArray(),"uiPreferences" to JSONArray())

    private inner class Fixture(private val proposed:Boolean=false):StudioService{
        var profile=draft()
        val calls=mutableListOf<String>()
        val trials=mutableListOf<String>()
        val saved=mutableListOf<JSONObject>()
        var hasProposal=proposed
        private fun proposal()=obj("id" to "ai-demo","key" to "test-key","base" to 1,
            "changes" to JSONArray(listOf(obj("field" to "name","before" to "审阅员","after" to "审阅助手"))))
        override suspend fun trial(profile:JSONObject,input:String):JSONObject{
            trials+=input
            return obj("text" to "夹具回执","parameters" to obj("modelId" to "one","protocol" to "local","toolsHidden" to 9,"wireEffort" to null))
        }
        override suspend fun call(op:String,args:JSONObject):JSONObject{
            calls+=op
            val pending=JSONArray(if(hasProposal)listOf(proposal())else emptyList())
            return when(op){
                "list"->obj("profiles" to JSONArray(listOf(profile)),"templates" to JSONArray(listOf(profile.copyObject().put("id","template").put("version",0))),"pending" to pending)
                "get"->obj("profile" to profile.copyObject(),"history" to JSONArray(listOf(profile.optInt("version"))),"pending" to pending)
                "compile"->obj("tokens" to 123,"preview" to "这是本地语气预览","prompt" to "六层编译结果","layers" to JSONArray(layerNames.keys.map{obj("key" to it,"tokens" to 20,"text" to "编译内容")}))
                "save"->{val next=args.getJSONObject("profile").copyObject();assertEquals(next.optInt("version"),args.getInt("expected"));next.put("version",next.optInt("version")+1);profile=next;saved+=next;obj("profile" to next.copyObject())}
                "decide"->{if(args.getBoolean("accept"))profile=profile.copyObject().put("name","审阅助手").put("version",2);hasProposal=false;obj("profile" to profile.copyObject())}
                else->error("Unexpected named operation: "+op)
            }
        }
    }
    private val model=StudioModel(ModelRef("local","one"),"模型一","本地","local",listOf("low","medium"),4096)
    private fun setup(f:Fixture,glass:Boolean=false,lead:String?=null){
        ui.setContent{HoshinoTheme(mode=if(glass)ThemeMode.Dark else ThemeMode.Light,style=if(glass)ThemeStyle.Glass else ThemeStyle.Original,motion=MotionLevel.Off){
            StudioDirectoryBody(f,listOf(model), emptyList(),{}, {},lead)
        }}
        ui.waitForIdle()
    }
    private fun editor(){ui.onNodeWithText("审阅员").performClick();ui.onNodeWithTag("studio.budget").assertExists()}
    private fun tapTab(i:Int){ui.onNodeWithTag("studio.tab."+i).performScrollTo().performClick();ui.waitForIdle()}
    @Test fun declaredTemplateOpensEditableDraftButDoesNotWriteUntilSave(){
        val f=Fixture();setup(f);ui.onNodeWithTag("studio.create").performClick()
        ui.onNodeWithTag("studio.template.template").performClick()
        ui.onNodeWithTag("studio.budget").assertExists()
        ui.runOnIdle{assertTrue(f.saved.isEmpty());assertTrue(f.trials.isEmpty())}
        ui.mainClock.advanceTimeBy(160);ui.waitForIdle()
        ui.onNodeWithTag("studio.save").performClick()
        ui.runOnIdle{assertEquals(1,f.saved.size);assertTrue(f.saved.single().optString("id").startsWith("ai-"));assertTrue(f.trials.isEmpty())}
    }
    @Test fun permissionIncreaseCanBeCancelledAndSelectionAloneDoesNotSave(){
        val f=Fixture();setup(f,glass=true);editor();tapTab(3)
        ui.onAllNodesWithText("自主").onFirst().performScrollTo().performClick()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle{assertTrue(f.saved.isEmpty());assertEquals("read",f.profile.getJSONObject("capabilities").getString("files"))}
        ui.onNodeWithTag("studio.save").assertIsNotEnabled()
    }
    @Test fun trustedPendingDeepLinkOpensDiffAndRejectionDoesNotApply(){
        val f=Fixture(proposed=true);setup(f,lead="ai-demo:test-key")
        ui.onNodeWithTag("studio.diff.reject").performScrollTo().performClick()
        ui.runOnIdle{assertEquals(1,f.calls.count{it=="decide"});assertEquals("审阅员",f.profile.optString("name"));assertEquals(1,f.profile.optInt("version"));assertTrue(f.trials.isEmpty())}
    }
    @Test fun trialNeedsExplicitConsentAndWritesNoProfile(){
        val f=Fixture();setup(f);editor()
        ui.mainClock.advanceTimeBy(160);ui.waitForIdle()
        ui.onNodeWithTag("studio.playground").performClick()
        val input=ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("studio.trial.input")),useUnmergedTree=true)
        input.performTextReplacement("检查假设")
        ui.onNodeWithTag("studio.trial.run").performScrollTo().performClick()
        ui.onNodeWithText("确认调用所选模型？").assertExists()
        ui.runOnIdle{assertTrue(f.trials.isEmpty())}
        ui.onNodeWithText("开始试跑").performClick()
        ui.onNodeWithText("夹具回执").assertExists()
        ui.runOnIdle{assertEquals(listOf("检查假设"),f.trials);assertTrue(f.saved.isEmpty())}
    }
    @Test fun installedReferencesToggleWithoutRewritingOwnerInstructions(){
        val ref=StudioReference("workflow","note-summary","笔记归纳")
        val before="只用本地资料"
        val added=toggleStudioReference(before,ref)!!
        assertTrue(added.startsWith(before));assertTrue(added.contains("note-summary"))
        assertEquals(before,toggleStudioReference(added,ref))
        assertNull(toggleStudioReference("x".repeat(6000),ref))
        assertNull(toggleStudioReference(before,StudioReference("skill","x\n其他命令","不合法标识")))
    }
    @Test fun radarTracksAxisAndClampsOffCanvas(){
        val center=Offset(100f,100f);val values=List(6){0}
        assertEquals(0,pickAxis(Offset(100f,70f),center,60f,values,3))
        assertEquals(3,pickAxis(center,center,60f,values,3))
        assertEquals(50,projectRadar(0,Offset(100f,70f),center,60f))
        assertEquals(100,projectRadar(0,Offset(100f,-45f),center,60f))
        assertEquals(0,projectRadar(0,Offset(100f,130f),center,60f))
    }
    @Test fun layerReorderPreservesIdentityAndCapsuleBoundCountsActualBytes(){
        val old=draft().objects("layers");val next=reordered(old,"output",0)
        assertEquals("output",next.first().getString("key"));assertEquals(old.size,next.size)
        assertEquals("identity",old.first().getString("key"))
        assertArrayEquals(byteArrayOf(1,2,3),readCapsule(ByteArrayInputStream(byteArrayOf(1,2,3))))
        assertThrows(IllegalArgumentException::class.java){readCapsule(ByteArrayInputStream(ByteArray(CAPSULE_MAX+1)))}
    }
}
