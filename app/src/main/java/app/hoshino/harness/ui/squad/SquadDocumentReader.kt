package app.hoshino.harness.ui.squad

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

internal data class SquadDocumentText(val text: String, val partial: Boolean, val label: String)

/** Reads displayable text only. Never extracts an archive to disk or loads relationships, media,
 * macros, fonts or remote resources. Call off the UI thread. Null means not actually decoded. */
internal fun readSquadDocument(file: File, name: String): SquadDocumentText? = try {
    if (!file.isFile || file.length() < 1L) null else {
        val head = file.inputStream().use { it.atMost(6) }
        val ext = name.substringAfterLast('.', "").lowercase()
        when {
            head.take(5).toByteArray().contentEquals("%PDF-".toByteArray()) ->
                if (Build.VERSION.SDK_INT >= 35 && file.length() <= 32L * 1024 * 1024) readPdfText(file) else null
            head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4b.toByte() ->
                if(file.length() <= 64L * 1024 * 1024) officeText(file,ext) else null
            ext in setOf("pdf","doc","docx","xls","xlsx","ppt","pptx","odt","ods","odp","zip","7z","rar","png","jpg","jpeg","webp","mp3","mp4","exe","apk","jar") -> null
            else -> plainText(file)
        }
    }
} catch (_: Exception) { null } catch (_: LinkageError) { null }

private const val TEXT_BYTES = 12 * 1024
private const val XML_BYTES = 1024 * 1024
private const val TOTAL_XML = 4 * XML_BYTES

private fun InputStream.atMost(n: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(n,8192))
    val buf = ByteArray(minOf(n,8192))
    while (out.size() < n) {
        val count = read(buf,0,minOf(buf.size,n-out.size()))
        if (count <= 0) break
        out.write(buf,0,count)
    }
    return out.toByteArray()
}
private fun plainText(f: File): SquadDocumentText? =
    f.inputStream().use{ decodePrefix(it.atMost(TEXT_BYTES+1)) }

internal fun readSquadStream(stream:InputStream, name:String):SquadDocumentText? {
    val excluded=setOf("pdf","doc","docx","xls","xlsx","ppt","pptx","odt","ods","odp","zip","7z","rar",
        "png","jpg","jpeg","webp","bmp","gif","mp3","mp4","exe","apk","jar")
    if(name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT) in excluded)return null
    val buf=stream.atMost(TEXT_BYTES+1)
    if(buf.take(5).toByteArray().contentEquals("%PDF-".toByteArray()) ||
       (buf.size>=4 && buf[0]==0x50.toByte() && buf[1]==0x4b.toByte()))return null
    return decodePrefix(buf)
}

private fun decodePrefix(buf:ByteArray):SquadDocumentText? {
    val charsetAndBom=when{
        buf.size>=2 && buf[0]==0xff.toByte() && buf[1]==0xfe.toByte()->Charsets.UTF_16LE to 2
        buf.size>=2 && buf[0]==0xfe.toByte() && buf[1]==0xff.toByte()->Charsets.UTF_16BE to 2
        buf.size>=3 && buf[0]==0xef.toByte() && buf[1]==0xbb.toByte() && buf[2]==0xbf.toByte()->Charsets.UTF_8 to 3
        else->Charsets.UTF_8 to 0
    }
    val partial=buf.size>TEXT_BYTES
    val (cs,bom)=charsetAndBom
    val decoder=cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val out=CharBuffer.allocate(buf.size+1)
    val used=minOf(TEXT_BYTES,buf.size)
    val result=decoder.decode(ByteBuffer.wrap(buf,bom,used-bom),out,!partial)
    if(result.isError)return null
    if(!partial && decoder.flush(out).isError)return null
    val s=String(out.array(),0,out.position())
    if(s.any{it.isISOControl() && it !in "\n\r\t"} || s.isBlank())return null
    return Excerpt().apply{append(s);cut=cut||partial}.result("文本")
}

/** Bound UTF-8 size rather than UTF-16 units; do not cut a surrogate pair. */
private class Excerpt {
    val text=StringBuilder()
    var used=0
    var cut=false
    fun append(s:String){
        if(s.isEmpty())return
        var i=0
        while(i<s.length){
            val cp=s.codePointAt(i)
            val n=when{cp<128->1;cp<2048->2;cp<65536->3;else->4}
            if(used+n>TEXT_BYTES){cut=true;return}
            text.appendCodePoint(cp);used+=n;i+=Character.charCount(cp)
        }
    }
    fun result(label:String):SquadDocumentText?=text.trim().toString().takeIf{it.isNotEmpty()}?.let{SquadDocumentText(it,cut,label)}
}

@android.annotation.TargetApi(35)
private fun readPdfText(f:File):SquadDocumentText? {
    val out=Excerpt()
    var hasContent=false
    ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { pdf ->
            val n=minOf(pdf.pageCount,12)
            out.cut=pdf.pageCount>n
            for (i in 0 until n) {
                if(out.used>=TEXT_BYTES-3){out.cut=true;break}
                pdf.openPage(i).use { page ->
                    val runs=page.textContents
                    if(runs.isEmpty()){out.cut=true;return@use}
                    var title=false
                    for(run in runs){
                        val s=run.text
                        if(s.isNotBlank()){
                            hasContent=true
                            if(!title){out.append("\n[第 ${i+1} 页]\n");title=true}
                            out.append(s);out.append("\n")
                        }
                        if(out.used>=TEXT_BYTES-3){out.cut=true;break}
                    }
                }
            }
        }
    }
    return if(hasContent)out.result("PDF 文字层") else null
}

private class Container(val archive:ZipFile){
    private var remaining=TOTAL_XML
    fun xml(entry: ZipEntry?, scan:(XmlPullParser,Int)->Unit):Boolean{
        if(entry==null || entry.isDirectory || remaining<1)return false
        val limit=minOf(XML_BYTES,remaining)
        if(entry.size !in 1L..limit.toLong())return false
        val bytes=archive.getInputStream(entry).use{it.atMost(limit+1)}
        remaining-=bytes.size
        require(bytes.size<=limit)
        val s=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        require(!s.contains("<!DOCTYPE",true) && !s.contains("<!ENTITY",true) && '\u0000' !in s)
        val parser=XmlPullParserFactory.newInstance().apply{isNamespaceAware=true}.newPullParser()
        // No DTD, resolver, schema, XInclude, or external reference processing.
        if(parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL))parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        require(!parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL))
        parser.setInput(StringReader(s))
        var count=0
        while(true){
            val type=parser.next()
            if(type==XmlPullParser.END_DOCUMENT)break
            require(type!=XmlPullParser.DOCDECL && parser.depth<=96 && ++count<=160_000)
            scan(parser,type)
        }
        return true
    }
    fun xml(path:String,scan:(XmlPullParser,Int)->Unit)=xml(archive.getEntry(path),scan)
}
private const val START=XmlPullParser.START_TAG
private const val END=XmlPullParser.END_TAG
private const val TEXT=XmlPullParser.TEXT
private fun officeText(f:File,ext:String):SquadDocumentText? = ZipFile(f).use{z->
    if(z.size()>3500)return@use null
    val c=Container(z)
    val out=Excerpt()
    val names=z.entries().asSequence().map{it.name}.toList()
    when{
        "word/document.xml" in names -> {
            var t=0
            require(c.xml("word/document.xml"){x,e->
                when{
                    e==START && x.name=="t"->t++
                    e==TEXT && t>0->out.append(x.text)
                    e==END && x.name=="t"->t--
                    e==END && x.name in setOf("p","br")->out.append("\n")
                    e==END && x.name=="tab"->out.append("\t")
                }
            })
            out.result("Word 正文")
        }
        names.any{slide.matches(it)} -> {
            val pages=names.filter{slide.matches(it)}.sortedBy{slide.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE}
            var content=false
            for((i,path) in pages.take(32).withIndex()){
                var t=0;var header=false
                val ok=c.xml(path){x,e->when{
                    e==START && x.name=="t"->t++
                    e==TEXT && t>0 && x.text.isNotBlank()->{
                        content=true
                        if(!header){out.append("\n[幻灯片 ${i+1}]\n");header=true}
                        out.append(x.text)
                    }
                    e==END && x.name=="t"->t--
                    e==END && x.name=="p"->out.append("\n")
                }}
                if(!ok)out.cut=true
                if(out.used>=TEXT_BYTES-3){out.cut=true;break}
            }
            out.cut=out.cut || pages.size>32
            if(content)out.result("PowerPoint 幻灯片文字") else null
        }
        names.any{sheet.matches(it)} -> excel(c,names,out)
        "content.xml" in names && ext in setOf("odt","ods","odp","odg","ott","ots","otp") -> {
            var body=0;var para=0
            require(c.xml("content.xml"){x,e->when{
                e==START && x.name=="body"->body++
                e==END && x.name=="body"->body--
                body>0 && e==START && x.name in setOf("p","h")->para++
                body>0 && para>0 && e==TEXT->out.append(x.text)
                body>0 && e==END && x.name in setOf("p","h")->{para--;out.append("\n")}
                body>0 && e==END && x.name=="tab"->out.append("\t")
                body>0 && e==END && x.name=="s"->out.append(" ")
            }})
            out.result("OpenDocument 正文")
        }
        else -> null // A ZIP directory is not its contents.
    }
}
private val sheet=Regex("""xl/worksheets/sheet(\d+)\.xml""")
private val slide=Regex("""ppt/slides/slide(\d+)\.xml""")
private fun excel(c:Container,names:List<String>,out:Excerpt):SquadDocumentText?{
    val shared=mutableListOf<String>()
    var inText=false;var str:StringBuilder?=null
    if("xl/sharedStrings.xml" in names){
        if(!c.xml("xl/sharedStrings.xml"){x,e->when{
            e==START && x.name=="si"->str=StringBuilder()
            e==START && x.name=="t"->inText=true
            e==TEXT && inText->str?.append(x.text)
            e==END && x.name=="t"->inText=false
            e==END && x.name=="si"->{if(shared.size<8192)shared+=str.toString() else out.cut=true;str=null}
        }})out.cut=true
    }
    val sheets=names.filter{sheet.matches(it)}.sortedBy{sheet.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE}
    var hasCell=false
    for((index,path) in sheets.take(24).withIndex()){
        var cell:StringBuilder?=null;var addr="";var kind="";var reading=false;var header=false
        val ok=c.xml(path){x,e->when{
            e==START && x.name=="c"->{cell=StringBuilder();addr=x.getAttributeValue(null,"r").orEmpty().take(24);kind=x.getAttributeValue(null,"t").orEmpty()}
            e==START && x.name in setOf("v","t")->reading=true
            e==TEXT && reading->cell?.append(x.text)
            e==END && x.name in setOf("v","t")->reading=false
            e==END && x.name=="c"->{
                val raw=cell?.toString().orEmpty()
                val v=if(kind=="s")raw.trim().toIntOrNull()?.let{shared.getOrNull(it)} else raw
                if(v==null)out.cut=true
                if(!v.isNullOrBlank()){
                    if(!header){out.append("\n[工作表 ${index+1}]\n");header=true}
                    hasCell=true
                    out.append("$addr: ");out.append(v);out.append("\n")
                }
                cell=null
            }
        }}
        if(!ok)out.cut=true
        if(out.used>=TEXT_BYTES-3){out.cut=true;break}
    }
    out.cut=out.cut || sheets.size>24
    return if(hasCell)out.result("Excel 单元格（缓存值）") else null
}
