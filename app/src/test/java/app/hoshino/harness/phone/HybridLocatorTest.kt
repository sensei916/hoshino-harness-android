package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.phone.ocr.OcrLine
import app.hoshino.harness.phone.ocr.PhoneOcr
import app.hoshino.harness.preview.PreviewApplication
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.*

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HybridLocatorTest {
    private fun make()=HybridLocator(ApplicationProvider.getApplicationContext())
    private val panel=ScreenSnapshot("a","org.example.desk",320,240,emptyList())
    private fun row(ref:String,label:String)=UiElement(ref,"Button",label,listOf(330,360,520,440),140,96,clickable=true)
    private fun body(query:String="蓝色星形",vision:Boolean=false)=JSONObject().put("target",query).put("vision",vision)
    private fun pixels(x0:Int=50,double:Boolean=false) = IntArray(320*240) { i ->
        val y=i/320-89
        fun shape(x:Int):Boolean = (x*x+y*y in 150..274) || (x in -2..2 && y in -10..10) ||
            (x in -8..8 && y in -1..1) || (x in 8..17 && y in -17..-9)
        if(shape(i%320-x0) || double && shape(i%320-224)) Color.rgb(25,49,220) else Color.WHITE
    }
    private fun bitmap(x0:Int=50)=Bitmap.createBitmap(pixels(x0),320,240,Bitmap.Config.ARGB_8888)
    private class Offline:PhoneOcr {
        var calls = 0
        var width = 0
        var lines:List<OcrLine> = emptyList()
        override val ready=true
        override suspend fun recognize(bitmap:Bitmap):List<OcrLine> {
            calls++
            width=bitmap.width
            return lines
        }
    }

    @Test fun deltaTreeWinsAndNeverExportsSensitiveOrAmbiguousControls()=runBlocking {
        val locator=make()
        val one=panel.copy(elements=listOf(row("e1","搜索")))
        val yes=locator.find("t",one,null,body("搜索",true),{error("no OCR")},{true}){error("no image")}
        assertEquals("tree",yes.getString("tier"));assertEquals("e1",yes.getString("ref"))
        val two=one.copy(elements=one.elements+row("e2","搜索"))
        val dup=locator.find("t",two,one,body("搜索",true),{error("no OCR")},{true}){error("no image")}
        assertEquals("ambiguous",dup.getString("reason"))
        for (state in listOf(one.copy(secure=true),one.copy(elements=listOf(row("e1","搜索").copy(password=true))),
            one.copy(elements=listOf(row("e1","验证码"))),one.copy(overlayPackages=listOf("outside")))) {
            val denied=locator.find("t",state,null,body(state.elements.firstOrNull()?.name ?: "搜索",true),{error("no OCR")},{true}){error("no image")}
            assertFalse(denied.has("data"));assertFalse(denied.getBoolean("matched"))
        }
        Unit
    }

    @Test fun dirtyOcrRunsOnceForUnchangedCanvasAndOnlyInChangedTiles()=runBlocking {
        val loc=make()
        val ocr=Offline()
        ocr.lines=listOf(OcrLine("地址",.97f,43,40,95,62))
        val hit=loc.find("oct",panel,null,body("地址"),{ocr},{true}){bitmap()}
        assertEquals("ocr",hit.getString("tier"));assertTrue(hit.getBoolean("matched"))
        val cached=loc.find("oct",panel,panel,body("地址"),{ocr},{true}){bitmap()}
        assertTrue(cached.getBoolean("cache"));assertEquals(1,ocr.calls)
        val absent=loc.find("oct",panel,panel,body(),{ocr},{true}){bitmap(80)}
        assertEquals("local",absent.getString("tier"));assertFalse(absent.has("data"))
        assertEquals(2,ocr.calls);assertTrue(ocr.width in 1..200)
        val black=loc.find("oct",panel,panel,body("地址",true),{ocr},{true}){Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888).apply{ eraseColor(Color.BLACK) }}
        assertEquals("blocked",black.getString("tier"))
        Unit
    }

    @Test fun cropProofIsShortLivedAndBoundToSessionAndFrame()=runBlocking {
        val loc=make()
        val sid=java.util.UUID.randomUUID().toString()
        val view=sid+"|5|1"
        val ask=loc.find(view,panel,null,body(vision=true),{null},{true}){bitmap()}
        assertEquals("vision",ask.getString("tier"))
        val bytes=java.util.Base64.getDecoder().decode(ask.getString("data"))
        assertTrue(bytes.size in 1..65536)
        assertEquals(255,bytes[0].toInt() and 255)
        val proposal=body().put("anchor_id",ask.getString("anchor_id")).put("box",JSONArray(listOf(94,288,216,451)))
        val cross=loc.find("other|5|1",panel,null,proposal,{null},{true}){bitmap()}
        assertEquals("stale_anchor",cross.getString("reason"))
        val changed=loc.find(view,panel,null,proposal,{null},{true}){bitmap(65)}
        assertEquals("stale_anchor",changed.getString("reason"))
        val saved=loc.find(view,panel,panel,proposal,{null},{true}){bitmap()}
        assertTrue(saved.toString(),saved.optBoolean("anchor_saved"))
        val local=make().find(view,panel,null,body(),{error("should skip OCR")},{true}){bitmap(150)}
        assertEquals("edges",local.getString("tier"))
        assertTrue(local.getInt("x") in 458..480)
        val replay=loc.find(view,panel,panel,proposal,{null},{true}){bitmap()}
        assertEquals("stale_anchor",replay.getString("reason"))
        Unit
    }

    @Test fun rejectsBlankAmbiguousAndOversizedRegions() {
        val region=PxRect(30,69,40,40)
        val t=EdgeField(320,240,pixels()).learn(region)!!
        val dup=EdgeField(320,240,pixels(double=true))
        assertNull(dup.search(t))
        assertNull(EdgeField(320,240,IntArray(320*240)).learn(region))
        assertNull(EdgeField.decode(ByteArray(202)))
        assertNull(HybridLocator.project(region,JSONArray(listOf(-1,22,30,58))))
        assertNull(HybridLocator.project(region,JSONArray(listOf(2,3,4,1001))))
        assertNull(HybridLocator.project(region,JSONArray(listOf(2,3,4,3))))
        assertEquals(region,HybridLocator.project(region,JSONArray(listOf(0,0,999,999))))
        val dense=Bitmap.createBitmap(IntArray(1080*800){ (it*7919009) or -0x1000000 },1080,800,Bitmap.Config.ARGB_8888)
        val jpeg=HybridLocator.jpeg(dense,PxRect(0,0,1080,800))
        assertTrue(jpeg!!.size in 1..65536);dense.recycle()
    }

    @Test fun reportHostLatencySeparatelyFromOnDeviceSla()=runBlocking {
        val loc=make()
        val base=panel.copy(elements=List(120){row("n"+it,"第"+it+"项")})
        val delta=base.copy(elements=base.elements.dropLast(1)+row("last","查询"))
        val query=body("查询")
        val pts=pixels(150)
        val model=EdgeField(320,240,pixels()).learn(PxRect(30,69,40,40))!!
        val a=mutableListOf<Double>()
        val b=mutableListOf<Double>()
        repeat(65){
            val at=System.nanoTime()
            val hit=loc.find("i",delta,base,query,{null},{true}){error("unexpected frame")}
            assertEquals("last",hit.optString("ref"))
            val mid=System.nanoTime()
            val match=EdgeField(320,240,pts).search(model)
            assertEquals(130,match?.rect?.x)
            if(it>=5){a.add((mid-at)/1e6);b.add((System.nanoTime()-mid)/1e6)}
        }
        println("HYBRID_HOST n=60 nodes=120 tree95="+a.sorted()[56]+" edge95="+b.sorted()[56]+" noDeviceCapture=true")
        Unit
    }
}
