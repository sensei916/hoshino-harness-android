package app.hoshino.harness.preview

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.preview.*
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.M4Card
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class, sdk=[36], qualifiers="w390dp-h844dp-port-mdpi")
class GlbWorkbenchEntry {
    @org.junit.Before fun record() { System.setProperty("roborazzi.test.record","true") }
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val model by lazy {
        val data=checkNotNull(javaClass.classLoader!!.getResourceAsStream("m4/gyroscope.glb")).use { it.readBytes() }
        GlbLoader(data).parse()
    }
    @Test fun inverseTransposePreservesPerpendicularsAndMirrors() {
        fun transform(x:Float):FloatArray {
            val mat=floatArrayOf(x,0f,0f,0f,0f,3f,0f,0f,0f,0f,.5f,0f,11f,3f,12f,1f)
            val target=FloatArray(3)
            writeNormal(checkNotNull(normalMatrix(mat)),target,0,1f,1f,0f)
            return target
        }
        val n=transform(2f)
        assertEquals(0f,n[0]*2-n[1]*3,.0001f)
        assertEquals(3f/sqrt(13f),n[0],.0001f)
        val mirror=transform(-2f)
        assertEquals(-n[0],mirror[0],.0001f)
        assertEquals(n[1],mirror[1],.0001f)
        assertNull(normalMatrix(FloatArray(16)))
    }
    @Test fun fiveIndependentChannelsHaveGeometryAndDistinctPixels() {
        val ao=VertexOcclusion.estimate(model)
        assertEquals(model.triangles*3,ao.size)
        assertTrue(ao.all { it in .1f..1f })
        assertTrue("AO min "+ao.min(),ao.max()-ao.min()>.12f)
        val hashes=mutableSetOf<Int>()
        for(mode in SurfaceMode.entries) {
            val pic=glbPoster(model,.58f,-.34f,1f,384,mode,ao)
            val pixels=IntArray(pic.width*pic.height)
            pic.getPixels(pixels,0,pic.width,0,0,pic.width,pic.height)
            assertTrue(pixels.count { it!=0 }>4500)
            if(mode==SurfaceMode.VertexAO) assertTrue(pixels.all { (it and 255)==((it shr 8) and 255) })
            if(mode==SurfaceMode.Sheet) for(i in 0..3) {
                var n=0
                for (x in 0..191) for (y in 0..191) if(pic.getPixel(i%2*192+x,i/2*192+y)!=0) n++
                assertTrue(n>1000)
            }
            hashes+=pixels.contentHashCode()
            pic.recycle()
        }
        assertEquals(5,hashes.size)
    }
    @Test fun tapEachMode() {
        val dir=File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews","glb").also { it.mkdirs() }
        compose.setContent { HoshinoTheme(mode=ThemeMode.Dark,motion=MotionLevel.Off) {
            Column(Modifier.fillMaxSize().testTag("panel").background(HoshinoTheme.colors.surface).padding(12.dp)) {
                M4Card { GlbViewer(model,false) }
            }
        } }
        compose.onNodeWithText("9200 个三角面").assertExists()
        for(mode in SurfaceMode.entries) {
            compose.onNodeWithTag("glb-"+mode.name).performClick()
            val name=if(mode==SurfaceMode.Shaded) "三维模型" else mode.label+"预览"
            compose.waitUntil(30000) { compose.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val output=File(dir,"model-"+mode.name+".png")
            compose.onNodeWithTag("panel").captureRoboImage(output.absolutePath)
            assertTrue(output.length()>2000)
        }
    }
}
