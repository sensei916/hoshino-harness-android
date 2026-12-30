package app.hoshino.harness.preview

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.*
import com.github.takahirom.roborazzi.captureRoboImage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class, sdk=[36], qualifiers="w390dp-h844dp-port-mdpi")
class MediaWorkbenchEntry {
    @org.junit.Before fun record() { System.setProperty("roborazzi.test.record","true") }
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private fun resource(name:String)=checkNotNull(javaClass.classLoader!!.getResourceAsStream("m4/$name"))
    private fun image(name:String)=resource(name).use { checkNotNull(BitmapFactory.decodeStream(it)) }
    private fun shot(name:String) {
        val dir=File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews","media").also { it.mkdirs() }
        compose.waitForIdle()
        val output=File(dir,"$name.png")
        compose.onNodeWithTag("media-panel").captureRoboImage(output.absolutePath)
        assertTrue(output.length()>2000)
    }
    private fun ui(content:@Composable ()->Unit) {
        compose.setContent { HoshinoTheme(mode=ThemeMode.Dark,motion=MotionLevel.Off) {
            Column(Modifier.fillMaxSize().testTag("media-panel").background(HoshinoTheme.colors.surface)
                .verticalScroll(rememberScrollState()).padding(12.dp)) { M4Card { content() } }
        } }
    }
    @Test fun variableFramesAndAnchors() {
        val t=Timeline("",4,200_000,20.0,true,longArrayOf(0,20_000,40_000,110_000,200_000),intArrayOf(),intArrayOf())
        assertEquals(2,t.at(.54))
        assertEquals(3,t.at(.55))
        assertEquals(3,t.at(1.0))
        assertEquals(0,t.at(-3.0))
        assertEquals(110_000L,t.time(3))
        assertEquals("01:01.457",timeLabel(61_457_890))
        val w=WaveWindow().zoom(2.0,.6)
        assertEquals(.6,w.time(.6),1e-6)
        val next=w.zoom(1.4,.25,.05)
        assertEquals(w.time(.25),next.time(.30),1e-6)
        assertEquals(1.0,next.follow(1.0).end,1e-6)
        assertTrue(runCatching { t.copy(pts=longArrayOf(0,117,113,117,118)) }.isFailure)
        assertTrue(runCatching { t.copy(rms=intArrayOf(2)) }.isFailure)
    }
    @Test fun scrubPinchChooseAndExport() {
        val movie=MovieFrames((0..8).map { image("frame-$it.jpg") },10000,(0..8).map { (500L+it*1125L) })
        val wave=IntArray(640) { ((it*37L+it*it*3L)%1000).toInt() }
        val t=Timeline("",300,10000000,30.0,false,null,wave,IntArray(640) { wave[it]*2/3 })
        var selection by mutableIntStateOf(0)
        var result: Pair<Int,Int>?=null
        ui { AudioWaveScrubber(t,movie,null,selection,{ selection=it },false,{}) { a,b -> result=a to b } }
        fun hit(name: String) { compose.onNodeWithTag("wave-"+name).performScrollTo().performClick();compose.waitForIdle() }
        compose.onNodeWithTag("wave-track").performScrollTo().performTouchInput {
            swipe(Offset(width*.1f,height*.5f),Offset(width*.35f,height*.5f),500L)
        }
        assertTrue("seek $selection",selection in 95..110)
        hit("start")
        val start=selection
        hit("next");hit("next");hit("next");hit("prev");hit("end")
        compose.onNodeWithTag("wave-range").assertTextContains("3 帧",substring=true)
        compose.onNodeWithTag("wave-track").performTouchInput {
            down(0,centerLeft+Offset(width*.38f,0f))
            down(1,centerLeft+Offset(width*.62f,0f))
            for(i in 1..7) {
                updatePointerTo(0,centerLeft+Offset(width*(.38f-.034f*i),0f))
                updatePointerTo(1,centerLeft+Offset(width*(.62f+.034f*i),0f))
                move()
            }
            up(0);up(1)
        }
        compose.onNodeWithText("1.0×").assertDoesNotExist()
        hit("in");hit("out")
        shot("01-wave-zoom")
        hit("save")
        assertEquals(start to start+3,result)
        hit("reset")
        compose.onNodeWithTag("wave-range").assertTextContains("300 帧",substring=true)
    }
    @Test fun compareTwoRealPictures() {
        val card=CraftPlate(image("vp-390-0.jpg"),image("vp-390-after.jpg"),"初稿","修订稿","repair")
        ui { CraftCompareContent(card) }
        compose.onNodeWithTag("craft-divider").performTouchInput { swipeLeft() }
        compose.onNodeWithText("52%").assertDoesNotExist()
        compose.onNodeWithTag("visual-compare").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(.46f) }
        compose.onNodeWithText("46%").assertExists()
        shot("02-split")
        compose.onNodeWithTag("craft-swap").performClick()
        compose.onNodeWithText("52%").assertExists()
    }
    @Test fun proofIsBoundToSpecificBytes() {
        val file=File.createTempFile("plate-",".jpg")
        try {
            val data=resource("vp-390-0.jpg").use { it.readBytes() }
            val hash=MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            val q=JSONObject().put("bytes",data.size).put("sha256",hash)
            file.writeBytes(data)
            assertTrue(readCraftProof(file,q).width>50)
            data[50]=(data[50].toInt() xor 4).toByte()
            file.writeBytes(data)
            assertTrue(runCatching { readCraftProof(file,q) }.isFailure)
        } finally { file.delete() }
    }
}
