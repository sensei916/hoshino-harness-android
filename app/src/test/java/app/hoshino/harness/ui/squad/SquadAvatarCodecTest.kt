package app.hoshino.harness.ui.squad

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import app.hoshino.harness.preview.PreviewApplication
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application=PreviewApplication::class,sdk=[36])
class SquadAvatarCodecTest {
    @Test fun sixDistinctBuiltInPortraitsAndStableDefault() {
        assertEquals(6,SquadAvatars.portraits.size)
        assertEquals(6,SquadAvatars.portraits.distinctBy{it.resource}.size)
        assertTrue(SquadAvatars.portraits.all{SquadAvatars.valid(it.id)})
        assertEquals(listOf("晴蓝","薄荷","星糖","桃露","暖橘","暮紫"),SquadAvatars.portraits.map{it.title})
        val resources=RuntimeEnvironment.getApplication().resources
        val pixels=SquadAvatars.portraits.map { portrait->
            val bitmap=checkNotNull(BitmapFactory.decodeResource(resources,portrait.resource))
            try {
                assertEquals(192,bitmap.width);assertEquals(192,bitmap.height)
                bitmap.getPixel(100,100)
            } finally {bitmap.recycle()}
        }
        assertEquals(6,pixels.distinct().size)
        assertTrue(SquadAvatars.valid(""))
        val defaults=listOf("lead","frontend","backend","qa").map{SquadAvatars.portrait("",it).id}
        assertEquals(4,defaults.distinct().size)
        assertSame(SquadAvatars.portrait("owl","frontend"),SquadAvatars.portrait("owl","backend"))
        listOf("https://example.org/a.png","content://photos/a","file:///profile.jpg","thumb1:0000","a".repeat(17000)).forEach{assertFalse(SquadAvatars.valid(it))}
    }
    @Test fun pickerNormalisesPixelsCentresCropAndDropsOriginalMetadata() {
        val image=Bitmap.createBitmap(384,128,Bitmap.Config.ARGB_8888)
        val colors=IntArray(384*128){ when(it%384){in 0..127->Color.RED; in 128..255->Color.GREEN;else->Color.BLUE} }
        image.setPixels(colors,0,384,0,0,384,128)
        val encoded=ByteArrayOutputStream().use { out->assertTrue(image.compress(Bitmap.CompressFormat.JPEG,95,out));out.toByteArray() }
        image.recycle()
        // Valid JPEG COM segment containing a canary, not exposed to the app or to model inputs.
        val privateComment="LOCAL-GALLERY-CANARY".encodeToByteArray()
        val source=encoded.take(2).toByteArray()+byteArrayOf(0xff.toByte(),0xfe.toByte(),0,(privateComment.size+2).toByte())+privateComment+encoded.drop(2).toByteArray()
        val key=SquadAvatars.fromImage(source)
        assertTrue(SquadAvatars.valid(key))
        val raw=Base64.decode(key.substringAfter(':'),Base64.NO_WRAP)
        assertTrue(raw.size<=10*1024);assertFalse(raw.toString(Charsets.ISO_8859_1).contains("LOCAL-GALLERY-CANARY"))
        val photo=checkNotNull(SquadAvatars.bitmap(key));assertEquals(128,photo.width);assertEquals(128,photo.height)
        for(x in listOf(8,64,119)){val pixel=photo.getPixel(x,64);assertTrue(Color.green(pixel)>200 && Color.red(pixel)<50 && Color.blue(pixel)<50)}
        photo.recycle()
        assertFalse(SquadAvatars.valid("thumb1:"+Base64.encodeToString(source,Base64.NO_WRAP)))
    }
}
