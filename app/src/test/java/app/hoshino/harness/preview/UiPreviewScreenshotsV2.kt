package app.hoshino.harness.preview

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.chat.ContextLensSheet
import app.hoshino.harness.ui.phone.PipBoard
import app.hoshino.harness.ui.preview.GlbLoader
import app.hoshino.harness.ui.preview.GlbViewer
import app.hoshino.harness.ui.settings.QuotaPoolPage
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.*
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Real Compose views. Session, display assignments, accounts and timings are clearly labelled fixtures.
 * Geometry, stills and audio amplitudes come from the Orbit project and the M4 film. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w390dp-h844dp-port-mdpi")
class UiPreviewScreenshotsV2 {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    @Before fun record() { System.setProperty("roborazzi.test.record","true") }
    private fun resource(path:String)=checkNotNull(javaClass.classLoader!!.getResourceAsStream(path))
    private fun bitmap(path:String)=resource(path).use { checkNotNull(BitmapFactory.decodeStream(it)) }
    private val mesh by lazy { GlbLoader(resource("m4/gyroscope.glb").use { it.readBytes() }).parse() }
    private val left by lazy { bitmap("m4/vp-390-0.jpg") }
    private val right by lazy { bitmap("m4/vp-390-after.jpg") }
    private val wide by lazy { bitmap("m4/vp-844-after.jpg") }
    private val film by lazy { JSONObject(resource("m45/reel.json").bufferedReader().use { it.readText() }) }
    private val track by lazy { Timeline.parse(film) }
    private val reel by lazy {
        MovieFrames((0..8).map { bitmap("m45/film-$it.jpg") },10000,(0..8).map { film.getJSONArray("positions").getLong(it) })
    }
    private val request=LatestExchange("把陀螺仪转台剪成展示片。先看模型，再对照两次渲染。","三维模型有 9,200 个三角面。我已整理两张视图，可以拖动滑块检查转轴和轮廓。")
    private val report=JSONObject("""{"done":2,"nodes":[
        {"id":"a","title":"检查模型拓扑","phase":"PASSED"},
        {"id":"b","title":"渲染四个角度","phase":"PASSED","dependencies":["a"]},
        {"id":"c","title":"核对转台片段","phase":"RUNNING","dependencies":["b"]},
        {"id":"d","title":"导出审片记录","phase":"READY","dependencies":["b","c"]}]}""")
    private val delivery=JSONObject("""{"choice":"auto","accounts":[
        {"id":"工作账号","state":"HEALTHY","calls":12,"switches":0},
        {"id":"本地推理","state":"HEALTHY","calls":4,"switches":0}],
        "lens":{"bytes":{"system":5440,"user":1508,"assistant":4207,"tool":12645,"tools":8435},
        "steps":[{"name":"模型解析","ms":201},{"name":"渲染预览","ms":431},{"name":"定位剪点","ms":137}]}}""")
    @Test fun mobile()=recordAt(390,844)
    @Config(qualifiers="w844dp-h390dp-land-mdpi") @Test fun landscape()=recordAt(844,390)
    @Config(qualifiers="w720dp-h840dp-port-mdpi") @Test fun foldable()=recordAt(720,840)
    @Config(qualifiers="w1280dp-h800dp-land-mdpi") @Test fun tablet()=recordAt(1280,800)
    @Config(qualifiers="w800dp-h1280dp-port-mdpi") @Test fun portrait()=recordAt(800,1280)
    @Config(qualifiers="w1920dp-h1080dp-land-mdpi") @Test fun desk()=recordAt(1920,1080)

    @Composable
    private fun exampleCanvas(width:Int) {
        M4Card {
            when(width) {
                390 -> CraftCompareContent(CraftPlate(left,right,"视角一","视角二","manual"))
                720,1280 -> GlbViewer(mesh,false)
                844 -> {
                    M4Heading("工作区产物",HIcons.Folder,"orbit · 横屏")
                    Image(wide.asImageBitmap(),"横屏预览",Modifier.fillMaxWidth().height(172.dp),contentScale=ContentScale.Fit)
                }
                else -> {
                    val frame=film.getJSONArray("framesPicked").getInt(1)
                    AudioWaveScrubber(track,reel,FrameStill(frame,track.time(frame),reel.frames[1]),
                        frame,{},false,{}) { _,_ -> }
                }
            }
        }
    }
    @Composable
    private fun monitor(state:DeskState,tab:Int,compact:Boolean) {
        if(tab==1) ContextLensSheet("demo",delivery.child("lens"),JSONObject()) {}
        else if(tab==2) QuotaPoolPage(delivery.items("accounts"))
        else {
            PipBoard(listOf(1,2),state.lane,{state.lane=it},{}) { lane ->
                Image((if(lane==1) left else right).asImageBitmap(),"虚拟屏示例 $lane",
                    Modifier.fillMaxSize().background(Color(0xFF08121C)),contentScale=ContentScale.Fit)
            }
            if(!compact) DeskSnapshot(delivery)
            else M4Card { M4Note("两路示例画面用于对照布局，未连接实体手机。") }
        }
    }
    private fun recordAt(w:Int,h:Int) {
        val dir=File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-v2").also { it.mkdirs() }
        val state=DeskState().apply { tasks=true }
        var dark by mutableStateOf(true)
        val multi=w>=690 && h>=460
        ui.setContent {
            HoshinoTheme(mode=if(dark)ThemeMode.Dark else ThemeMode.Light,motion=MotionLevel.Off) {
                Box(Modifier.requiredSize(w.dp,h.dp).testTag("v2-window")) {
                    DeskShell(state,"轨道仪 · 示例","双核自动",true,true,{},chat={},
                        activity={ compact -> DeskActivity(request,report,delivery.child("lens").items("steps"),compact) {} },
                        canvas={ exampleCanvas(w) },monitor={ i,narrow -> monitor(state,i,narrow) })
                }
            }
        }
        for(isDark in listOf(true,false)) {
            ui.runOnIdle { dark=isDark }
            ui.waitForIdle()
            ui.onNodeWithTag("desk-center").assertIsDisplayed()
            if(multi) {
                ui.onNodeWithTag("desk-left").assertIsDisplayed()
                ui.onNodeWithTag("desk-right").assertIsDisplayed()
            } else ui.onNodeWithTag("thumb-2").assertIsDisplayed()
            if(w==720||w==1280) {
                if(w==1280) ui.onNodeWithTag("glb-Sheet").performClick()
                val description=if(w==1280)"四视图预览" else "三维模型"
                ui.waitUntil(30_000) { ui.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
            }
            ui.mainClock.advanceTimeBy(380)
            ui.waitForIdle()
            val variant=if(isDark) "dark" else "light"
            val target=File(dir,"m45-${w}x${h}-$variant.png")
            ui.onNodeWithTag("v2-window").captureRoboImage(target.absolutePath)
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(target.path,bounds)
            assertEquals(w,bounds.outWidth)
            assertEquals(h,bounds.outHeight)
            assertTrue(target.length()>3000)
        }
    }
}
