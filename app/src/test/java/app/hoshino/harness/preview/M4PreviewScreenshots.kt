package app.hoshino.harness.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.phone.AmbientRadarContent
import app.hoshino.harness.ui.chat.ContextLensSheet
import app.hoshino.harness.ui.chat.CorePill
import app.hoshino.harness.ui.iui.NativeWidget
import app.hoshino.harness.ui.preview.GlbLoader
import app.hoshino.harness.ui.preview.GlbViewer
import app.hoshino.harness.ui.preview.glbPoster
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

/** Preview data are deterministic examples, never used as measured performance or test-pass evidence. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class, sdk=[36], qualifiers="w390dp-h844dp-port-mdpi")
class M4PreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun resource(name:String) = checkNotNull(javaClass.classLoader!!.getResourceAsStream("m4/$name"))
    private val mesh by lazy { GlbLoader(resource("gyroscope.glb").use { it.readBytes() }).parse() }
    private fun image(name:String) = resource(name).use { checkNotNull(BitmapFactory.decodeStream(it)) }
    private val before by lazy { image("vp-390-0.jpg") }
    private val after by lazy { image("vp-390-after.jpg") }
    private val wide by lazy { image("vp-844-after.jpg") }
    private val desktop by lazy { image("vp-1280-after.jpg") }
    private val movie by lazy {
        val frames = (0..8).map { image("frame-$it.jpg") }
        MovieFrames(frames,10000,(0..8).map { (500L+it*1125L) })
    }
    private val scope by lazy { JSONObject("""{
      "embedded":true,"ready":true,"choice":"auto","active":false,"last":{"core":"codex"},
      "gate":{"status":{"state":"REPAIR","issues":[]},"domains":{
         "web":["static","server","console_zero_err","viewport_390","viewport_844","viewport_1280","interaction_live","anim_multiframe"],
         "api":["static","deps","cold_start","health_probe","api_normal","api_invalid","api_boundary","process_cleanup"],
         "script":["static","deps","execution","idempotency"],"android":["compile","unit_test","apk_align_sign","assets_diff_zero","manifest_perms"],
         "3d":["mesh_manifold","normals_valid","poly_budget","origin_scale","render_4view"],
         "media":["ffprobe_codec","bt709_mobile_compat","av_sync","no_black_freeze","loudness_norm"],
         "cross_app":["target_pkg_verified","state_postcondition","audit_recorded"],
         "research":["grounding","source_freshness"]},
         "proof":{"static":{"ok":true},"server":{"ok":true},"console_zero_err":{"ok":true},"viewport_390":{"ok":true},
         "viewport_844":{"ok":true},"viewport_1280":{"ok":true},"interaction_live":{"ok":true},"anim_multiframe":{"ok":true},
         "mesh_manifold":{"ok":true},"normals_valid":{"ok":true},"origin_scale":{"ok":true},"poly_budget":{"ok":true},"render_4view":{"ok":true},
         "unit_test":{"ok":false,"detail":"示例 · 缺少预期值"},"compile":{"ok":true},"deps":{"ok":true},"ffprobe_codec":{"ok":true}}},
      "lens":{"bytes":{"system":4820,"tools":9230,"user":1840,"assistant":5720,"tool":6740},
       "dsh":{"reason":"hit","breaks":1},"codex":{"reason":"tools","breaks":2},"terminal":{"events":3,"rawBytes":12316,"briefBytes":950},
       "preferences":{"trim":true,"pin":"保留源文件，给出可核验的结果。"},
       "steps":[{"name":"codegraph_query","ms":18},{"name":"browser_verify","ms":425},{"name":"media_probe","ms":122},{"name":"phone_observe","ms":174}]},
      "accounts":[{"id":"工作空间 A","calls":18,"state":"HEALTHY","switches":1},
        {"id":"工作空间 B","calls":31,"state":"COOLDOWN","switches":2},{"id":"本地推理","calls":6,"state":"HEALTHY"}]
    }""") }
    private val stats=JSONObject("""{"cache":{"requests":26,"cachedTokens":13811,"inputTokens":6018,"hitRate":0.696}}""")

    @Before fun setup() {
        System.setProperty("roborazzi.test.record","true")
        Hoshino.resetStore()
    }
    @Test fun portrait() = pages(390,844)
    @Config(qualifiers="w844dp-h390dp-land-mdpi")
    @Test fun landscape() = pages(844,390)
    @Config(qualifiers="w1280dp-h800dp-land-mdpi")
    @Test fun tablet() = pages(1280,800)

    @Test fun binaryGeometryRotatesAndTruncatedInputsAreRejected() {
        assertEquals(9200,mesh.triangles)
        val p=glbPoster(mesh,.3f,.4f,1f,192)
        val r=glbPoster(mesh,.9f,.4f,1f,192)
        var delta=0
        for(y in 0..191)for(x in 0..191)if(p.getPixel(x,y)!=r.getPixel(x,y))delta++
        assertTrue(delta>1300)
        assertTrue(runCatching { GlbLoader(resource("gyroscope.glb").use { it.readBytes() }.copyOf(256)).parse() }.isFailure)
        p.recycle();r.recycle()
    }
    private fun pages(width:Int,height:Int) {
        val dir=File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews","m4").also { it.mkdirs() }
        val names=listOf("dashboard","gallery","timeline","context","quota","mesh","model","video","micro","radar","displays")
        var screen by mutableIntStateOf(0)
        var dark by mutableStateOf(true)
        compose.setContent {
            HoshinoTheme(mode=if(dark)ThemeMode.Dark else ThemeMode.Light,motion=MotionLevel.Off) {
                Box(Modifier.requiredSize(width.dp,height.dp)) {
                    val tab=when (screen) { 6,7 -> 1; in 8..10 -> 0; else -> screen }
                    HudLayout("陀螺工坊  ·  演示数据",scope,tab,{ screen=it },{},{}) {
                        key(screen) {
                            when(screen) {
                                0 -> HudOverview(scope,stats,{screen=it})
                                1 -> M4Card { VisualDiffSlider(before,after) }
                                2 -> M4Card {
                                    M4Heading("文件历史",HIcons.Fork,"第 3 轮")
                                    Text("scene.kt",color=HoshinoTheme.colors.text,style=HoshinoTheme.type.title)
                                    TextChangePreview(JSONObject("""{"line":21,"removed":2,"added":2,"before":["val radius = 32","val axis = 8"],"after":["val radius = 36","val axis = 12"]}"""))
                                }
                                3 -> ContextLensSheet("",scope.child("lens"),stats,{})
                                4 -> QuotaPoolPage(scope.items("accounts"))
                                5 -> ComputeMeshContent(JSONObject("""{"online":true,"paired":true,"host":"127.0.0.1","port":17732,"capabilities":{"tasks":["blender","verify"]}}"""),
                                    false,true,"","",{},{},{})
                                6 -> M4Card { GlbViewer(mesh,false) }
                                7 -> M4Card { MediaFrameScrubber(movie) }
                                8 -> M4Card { micro() }
                                9 -> AmbientRadarContent("尺寸  390 × 844\n尺寸  390 × 844\n尺寸  1280 × 800",false,"",true,{},{},{},{})
                                10 -> M4Card {
                                    M4Heading("多视口预览",HIcons.Phone,"浏览器截图")
                                    DisplayTiles(listOf(before,wide,desktop))
                                }
                            }
                        }
                    }
                }
            }
        }
        for (mode in listOf(true,false)) {
            compose.runOnIdle { dark=mode;screen=0 }
            compose.waitForIdle()
            for ((page,name) in names.withIndex()) {
                if(page in 1..5) {
                    compose.onNodeWithTag("hud-tab-"+page).performScrollTo().performClick()
                } else compose.runOnIdle { screen=page }
                compose.waitForIdle()
                if(page==6)compose.waitUntil(15000) {
                    compose.onAllNodesWithContentDescription("三维模型").fetchSemanticsNodes().isNotEmpty()
                }
                compose.mainClock.advanceTimeBy(500)
                compose.waitForIdle()
                val target=File(dir,"m4-${width}x${height}-${if(mode)"dark" else "light"}-${name}.png")
                compose.onNodeWithTag("delivery-hud").captureRoboImage(target.absolutePath)
                assertTrue(target.length()>1600)
                if(page==8 && height>=800) {
                    compose.onNodeWithText("+").performScrollTo().performClick()
                    compose.waitForIdle()
                    compose.onNodeWithText("13",substring=true).assertExists()
                }
            }
        }
    }

    @Composable private fun DisplayTiles(images:List<Bitmap>) {
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            images.forEach { image -> Image(image.asImageBitmap(),"预览",Modifier.weight(1f).height(178.dp),contentScale=ContentScale.Fit) }
        }
    }

    @Composable private fun micro() {
        var state by remember { mutableStateOf(JSONObject()) }
        CorePill("auto",true) {}
        val rows=remember { listOf(
            """{"id":"timeline","type":"counter","title":"镜头清单","items":[{"id":"n","label":"已完成","value":12,"max":24,"unit":"个"}]}""",
            """{"id":"bar","type":"progress_bar","title":"交付进度","items":[{"id":"n","label":"质检","value":75,"unit":"%"}]}""",
            """{"id":"sw","type":"switch","title":"输出选项","items":[{"id":"s","label":"内嵌字幕","value":true},{"id":"d","label":"保留旁白","value":true}]}"""
        ).map(::JSONObject) }
        for(w in rows)NativeWidget(w,state,{key,value->state=JSONObject(state.toString()).put(key,value)},{})
    }
}
