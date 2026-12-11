package app.hoshino.harness.core

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.ui.squad.squadStorage
import app.hoshino.harness.ui.squad.readSquadStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[36])
class LocalDocumentRefsTest {
    class GiantMeta : ContentProvider(){
        override fun onCreate()=true
        override fun getType(uri:Uri)="text/plain"
        override fun query(uri:Uri, projection:Array<out String>?, selection:String?, selectionArgs:Array<out String>?, sortOrder:String?):Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)).apply{addRow(arrayOf("巨大日志.txt",7_000_000_000L))}
        override fun insert(uri:Uri,values:ContentValues?):Uri?=null
        override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
        override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
    }

    @Test fun giantDocumentSelectionPersistsMetadataWithoutOpeningOrCopyingBytes()=runBlocking{
        val context=ApplicationProvider.getApplicationContext<Context>()
        val uri=Uri.parse("content://squad.ref.fixture/opaque-customer-token")
        val content=context.contentResolver
        ShadowContentResolver.registerProviderInternal("squad.ref.fixture",GiantMeta())
        val bytesRead=AtomicInteger()
        val openings=AtomicInteger()
        shadowOf(content).registerInputStreamSupplier(uri){
            openings.incrementAndGet()
            object:InputStream(){
                override fun read():Int {bytesRead.incrementAndGet();return 97}
                override fun read(buf:ByteArray,off:Int,len:Int):Int{
                    buf.fill(97,off,off+len);bytesRead.addAndGet(len);return len
                }
            }
        }
        val storage=squadStorage(context)
        val selected=storage.reference(uri)
        assertEquals(7_000_000_000L,selected.info.bytes)
        assertTrue(selected.info.reference)
        assertEquals(0,openings.get())
        assertEquals(0,bytesRead.get())
        assertTrue(content.persistedUriPermissions.any{it.uri==uri && it.isReadPermission})
        assertEquals("巨大日志.txt",LocalDocumentRefs(context).lookup(selected.info.id)?.name)
        val latest=storage.forDispatch(selected)
        assertTrue(latest.info.readable)
        assertTrue(latest.info.partial)
        assertEquals(12*1024,latest.content?.length)
        assertTrue(bytesRead.get() in 12*1024..12*1024+1)
        assertEquals(1,openings.get())
        assertFalse(java.io.File(context.filesDir,"squad-files-v1").exists())
    }

    @Test fun saveActionStreamsOriginalBytesAndRemainsAvailableAfterRegistryReopen()=runBlocking{
        val context=ApplicationProvider.getApplicationContext<Context>()
        val uri=Uri.parse("content://squad.copy.fixture/binary")
        val input=byteArrayOf(0,1,2,250.toByte(),255.toByte())
        ShadowContentResolver.registerProviderInternal("squad.copy.fixture",GiantMeta())
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri){input.inputStream()}
        val local=LocalDocumentRefs(context)
        val id=local.pick(uri).id
        val another=LocalDocumentRefs(context)
        val ref=requireNotNull(another.lookup(id))
        val out=ByteArrayOutputStream()
        another.copy(ref){out}
        assertArrayEquals(input,out.toByteArray())
        assertEquals(id,another.pick(uri).id)
    }

    @Test fun nonSeekableUtf16AndOpaqueFileAreNotTreatedAsFullText() {
        val bytes=byteArrayOf(0xff.toByte(),0xfe.toByte())+"启用引用".toByteArray(Charsets.UTF_16LE)
        assertEquals("启用引用",readSquadStream(bytes.inputStream(),"设置.txt")?.text)
        assertNull(readSquadStream("%PDF-1.7 Canaries".byteInputStream(),"mystery.dat"))
        assertNull(readSquadStream("not Excel".byteInputStream(),"bad.xlsx"))
    }
}
