package app.hoshino.harness.ui.squad

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import app.hoshino.harness.core.LocalDocumentRefs
import app.hoshino.harness.core.AppMedia
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val SQUAD_MAX_FILES = 3
internal const val SQUAD_INLINE_BYTES = 16 * 1024
internal const val SQUAD_MAX_FILE_BYTES = 100 * 1024 * 1024
private const val SQUAD_STORAGE_BYTES = 500L * 1024 * 1024

data class SquadFileInfo(val id: String, val name: String, val bytes: Long, val readable: Boolean = false, val kind: String = "", val partial: Boolean = false, val reference: Boolean = false)

class SquadFile internal constructor(val info: SquadFileInfo, internal val content: String?) {
    init {
        require(if(info.reference) info.bytes>=-1L else info.bytes in 0..SQUAD_MAX_FILE_BYTES.toLong())
        require(info.name.isNotBlank() && info.name.length <= 140 && info.name.none { it.isISOControl() || it in "/\\" })
        require(info.readable == (content != null || info.kind == "image"))
        require(content == null || content.toByteArray(Charsets.UTF_8).size <= SQUAD_INLINE_BYTES)
    }
}

internal class SquadFileStorage(private val root: File, private val maxBytes: Int = SQUAD_MAX_FILE_BYTES, private val refs:LocalDocumentRefs?=null) {
    private companion object {
        val writes = Mutex()
        val id = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    }

    private fun file(key: String): File {
        require(id.matches(key)) { "附件编号无效" }
        return File(root, "$key.blob")
    }

    suspend fun import(name: String, input: InputStream): SquadFile = withContext(Dispatchers.IO) {
        writes.withLock {
            check(root.isDirectory || root.mkdirs()) { "无法创建本地附件目录" }
            val available = SQUAD_STORAGE_BYTES - root.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
            check(available >= 0) { "群聊本地附件空间已满" }
            val key = UUID.randomUUID().toString()
            val result = file(key)
            var finished = false
            try {
                var bytes = 0
                result.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        bytes += n
                        require(bytes <= maxBytes) { "单个附件最大 100 MB" }
                        check(bytes <= available) { "群聊本地附件空间已满" }
                        out.write(buffer, 0, n)
                    }
                }
                val image = looksLikeSquadImage(result)
                val read = if (image) null else readSquadDocument(result,name)
                val inline = read?.text?.take(4000)?.takeUnless { it.isBlank() }
                val partial = read != null && (read.partial || read.text.length > 4000)
                val label = name.filterNot { it.isISOControl() || it in "/\\" || Character.getType(it) == Character.FORMAT.toInt() }
                    .trim().take(100).ifBlank { "附件" }
                SquadFile(SquadFileInfo(key,label,bytes.toLong(),inline != null || image,if(image)"image" else read?.label.orEmpty(),partial),inline).also{finished=true}
            } finally {
                if (!finished) result.delete()
            }
        }
    }

    suspend fun reference(uri:Uri):SquadFile {
        val ref=checkNotNull(refs).pick(uri)
        val image=isReferenceImage(ref)
        return SquadFile(SquadFileInfo(ref.id,ref.name,ref.bytes ?: -1L,image,if(image)"image" else "",false,true),null)
    }

    suspend fun forDispatch(file:SquadFile):SquadFile {
        if(!file.info.reference)return file
        val access=checkNotNull(refs)
        val ref=access.lookup(file.info.id) ?: return unresolvable(file.info)
        val info=file.info.copy(bytes=ref.bytes ?: -1L, name=ref.name)
        return try {
            if(isReferenceImage(ref)){
                // Verify the scope still resolves at dispatch, without retaining any original bytes.
                withContext(Dispatchers.IO){ checkNotNull(access.open(ref)).use{ it.read() } }
                SquadFile(info.copy(readable=true,kind="image",partial=false),null)
            }else{
                val doc=access.read(ref)
                SquadFile(info.copy(readable=doc!=null,kind=doc?.label.orEmpty(),partial=doc?.partial==true),doc?.text)
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){unresolvable(info)}
    }

    private fun isReferenceImage(ref:app.hoshino.harness.core.LocalDocumentRef) =
        ref.mime?.lowercase() in setOf("image/png","image/jpeg","image/webp","image/gif","image/bmp") ||
            ref.name.substringAfterLast('.',"").lowercase() in setOf("png","jpeg","jpg","webp","gif","bmp")

    private fun unresolvable(info: SquadFileInfo) = SquadFile(info.copy(readable=false,kind="unavailable",partial=false),null)

    fun selectedImageBlock(info: SquadFileInfo, media:AppMedia, label:String):org.json.JSONObject {
        check(info.kind=="image" && info.readable)
        if(info.reference) {
            val access=checkNotNull(refs)
            val ref=checkNotNull(access.lookup(info.id)){"图片引用失效，请重新选择"}
            return media.imageBlock({access.open(ref)},label,pixelLimit=40_000_000)
        }
        return media.imageBlock(file(info.id).also{check(it.isFile && it.length()==info.bytes)},label)
    }

    suspend fun discard(file: SquadFile) = withContext(Dispatchers.IO) {
        if(file.info.reference) false else this@SquadFileStorage.file(file.info.id).delete()
    }

    suspend fun copy(info: SquadFileInfo, openDestination: () -> OutputStream?) = withContext(Dispatchers.IO) {
        if(info.reference){
            val access=checkNotNull(refs)
            access.copy(checkNotNull(access.lookup(info.id)){"原文件引用已失效"},openDestination)
            return@withContext
        }
        val source=file(info.id)
        check(source.isFile && source.length()==info.bytes) { "找不到这份附件原件" }
        source.inputStream().buffered().use{input->
            checkNotNull(openDestination()) { "无法打开保存位置" }.buffered().use{out->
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

    // Drafts abandoned for a day may be reclaimed; all attachments still visible in rooms are protected.
    suspend fun prune(referenced: Set<String>) = withContext(Dispatchers.IO) {
        writes.withLock {
            val olderThan=System.currentTimeMillis()-86_400_000L
            root.listFiles().orEmpty().filter{ f -> f.extension=="blob" && id.matches(f.nameWithoutExtension) &&
                f.nameWithoutExtension !in referenced && f.lastModified()<olderThan }.forEach{it.delete()}
        }
    }
}

internal fun squadStorage(context: Context)=SquadFileStorage(File(context.filesDir,"squad-files-v1"),refs=LocalDocumentRefs(context))

internal fun readTextIfSupported(bytes: ByteArray): String? {
    if(bytes.size !in 1..SQUAD_INLINE_BYTES)return null
    val body=runCatching{
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    }.getOrNull()
    return body?.takeIf{it.isNotBlank() && !it.startsWith("%PDF-") && it.none{c->c.isISOControl() && c !in "\t\r\n"}}
}

private fun looksLikeSquadImage(source: File): Boolean {
    if(source.length() !in 12..(32L*1024*1024))return false
    val header=ByteArray(12).also{bytes->java.io.DataInputStream(source.inputStream()).use{it.readFully(bytes)}}
    fun hex(vararg ints:Int)=ints.indices.all{header[it].toInt() and 0xff==ints[it]}
    val magic=hex(0x89,0x50,0x4e,0x47) || hex(0xff,0xd8,0xff) || hex(0x47,0x49,0x46,0x38) ||
        hex(0x42,0x4d) || (hex(0x52,0x49,0x46,0x46) && String(header,8,4,Charsets.US_ASCII)=="WEBP")
    if(!magic)return false
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(source.path,bounds)
    return bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=40_000_000
}
