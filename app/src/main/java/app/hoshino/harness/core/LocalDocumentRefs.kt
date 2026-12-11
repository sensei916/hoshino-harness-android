package app.hoshino.harness.core

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.hoshino.harness.ui.squad.SquadDocumentText
import app.hoshino.harness.ui.squad.readSquadDocument
import app.hoshino.harness.ui.squad.readSquadStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class LocalDocumentRef(
    val id:String, val name:String, val bytes:Long?, val mime:String?,
)

/** The app records a scoped Android document grant, not a second copy or a server-side upload. */
internal class LocalDocumentRefs(context:Context) {
    private val resolver=context.applicationContext.contentResolver
    private val records=context.applicationContext.getSharedPreferences("hoshino-document-refs-v1",Context.MODE_PRIVATE)

    companion object {
        const val PREFIX="docref:"
        private val idPattern=Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        private val lock=Mutex()
        internal fun validId(id:String)=idPattern.matches(id)
        internal fun cleanLabel(value:String):String =
            value.filterNot{it.isISOControl() || it in "/\\" || Character.getType(it)==Character.FORMAT.toInt()}
                .trim().take(140).ifBlank{"原文件"}
    }

    suspend fun pick(uri:Uri):LocalDocumentRef = withContext(Dispatchers.IO) {
        require(uri.scheme==ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()) {"请通过系统文件选择器引用文件"}
        lock.withLock {
            val same=records.all.entries.asSequence().firstOrNull { (id,value)->
                validId(id) && value is String && runCatching{JSONObject(value).optString("uri")==uri.toString()}.getOrDefault(false)
            }?.key
            val key=same ?: UUID.randomUUID().toString()
            // Only an explicit owner selection grants this URI; never ask for all-files access.
            try {
                resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }catch(_:SecurityException){
                error("这个文件来源不允许长期引用。请在系统文件选择器里重新选取。")
            }
            var name="原文件"
            var length:Long?=null
            runCatching{
                resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use { c->
                    if(c.moveToFirst()){
                        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf{it>=0}?.let{col->name=cleanLabel(c.getString(col).orEmpty())}
                        c.getColumnIndex(OpenableColumns.SIZE).takeIf{it>=0 && !c.isNull(it)}?.let{col->length=c.getLong(col).takeIf{it>=0L}}
                    }
                }
            }
            val mime=runCatching{resolver.getType(uri)}.getOrNull()?.take(120)
            val record=JSONObject().put("name",name).put("uri",uri.toString())
                .put("size",length ?: JSONObject.NULL).put("mime",mime ?: JSONObject.NULL)
            check(records.edit().putString(key,record.toString()).commit()){"无法保存原文件引用"}
            LocalDocumentRef(key,name,length,mime)
        }
    }

    fun lookup(id:String):LocalDocumentRef? {
        val record=record(id) ?: return null
        return LocalDocumentRef(id,cleanLabel(record.optString("name")),
            record.optLong("size",-1L).takeIf{it>=0L}, if(record.isNull("mime"))null else record.optString("mime"))
    }

    private fun record(id:String):JSONObject? {
        if(!validId(id))return null
        return records.getString(id,null)?.let{runCatching{JSONObject(it)}.getOrNull()}
    }
    private fun uri(id:String):Uri {
        val address=record(id)?.optString("uri") ?: error("引用已经失效，请重新选择原文件")
        return Uri.parse(address).also{check(it.scheme==ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrBlank())}
    }

    fun open(ref:LocalDocumentRef):InputStream? = resolver.openInputStream(uri(ref.id))

    /** For seekable structured documents, the parser reads the original descriptor; for remote
     * streaming sources, read a small prefix. In either case no whole-file upload/copy. */
    suspend fun read(ref:LocalDocumentRef):SquadDocumentText? = withContext(Dispatchers.IO) {
        val source=uri(ref.id)
        val decoded=try {
            resolver.openFileDescriptor(source,"r")?.use { handle ->
                if(handle.statSize>0L)readSquadDocument(File("/proc/self/fd/${handle.fd}"),ref.name) else null
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        if(decoded!=null)return@withContext decoded
        checkNotNull(resolver.openInputStream(source)){"原文件无法读取，请重新选取"}.use{readSquadStream(it,ref.name)}
    }

    suspend fun copy(ref:LocalDocumentRef, openDestination:()->OutputStream?) = withContext(Dispatchers.IO) {
        checkNotNull(open(ref)){"原文件无法读取，请重新选取"}.buffered().use{input->
            checkNotNull(openDestination()){"无法打开保存位置"}.buffered().use{out->
                val buffer=ByteArray(64*1024)
                while(true){
                    ensureActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    out.write(buffer,0,n)
                }
            }
        }
    }
}
