package app.hoshino.harness.ui.tools

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.core.WorkspaceDavController
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = app.hoshino.harness.preview.PreviewApplication::class, sdk=[36])
class WorkspaceDavUiTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
    @After fun clean(){scope.cancel()}
    @Test fun rootCannotShareAndWriteNeverDefaultsOn(){
        val ctl=WorkspaceDavController(ui.activity.applicationContext,scope){_,_->error("No bridge call before native consent")}
        ui.setContent{HoshinoTheme{WorkspaceDavSheet(ctl,"/root/workspace") {}}}
        ui.onNodeWithText("先在文件页打开要分享的子目录，不能分享整个工作区。").assertExists()
        ui.onNodeWithText("验证并开启 10 分钟").assertIsNotEnabled()
        ui.onNodeWithText("允许编辑临时副本").assertExists()
        assertEquals(0,ctl.state.value.port)
    }
    @Test fun nativeGrantIsOneUseAndStopImmediatelyRevokes(){
        lateinit var ctl: WorkspaceDavController
        var session="";var secondClaimRejected=false
        ctl=WorkspaceDavController(ui.activity.applicationContext,scope){action,req->
            if(action=="workspace-dav-stop")JSONObject()
            else{
                val claim=JSONObject().put("op","start").put("proof",req.getString("proof"))
                val value=ctl.callback("workspace-dav-claim",claim)
                session=value.getString("id")
                assertEquals("export",value.getString("directory"));assertFalse(value.getBoolean("write"))
                secondClaimRejected=runCatching{ctl.callback("workspace-dav-claim",claim)}.isFailure
                JSONObject().put("port",33445).put("count",2)
            }
        }
        assertTrue(runCatching{ctl.callback("workspace-dav-claim",JSONObject().put("op","start").put("proof","unapproved"))}.isFailure)
        runBlocking{ctl.start("/root/workspace/export",false)}
        assertTrue(secondClaimRejected);assertTrue(ctl.showPassword().length>=40)
        assertTrue(ctl.callback("workspace-dav-active",JSONObject().put("id",session)).getBoolean("ok"))
        ctl.stop()
        assertFalse(ctl.callback("workspace-dav-active",JSONObject().put("id",session)).getBoolean("ok"))
        assertEquals("",ctl.showPassword())
    }
}
